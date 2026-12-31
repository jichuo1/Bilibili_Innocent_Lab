// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import android.graphics.SurfaceTexture
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.app.Activity
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameAudioClockCompensation.Mode as AudioMode
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.MediaPreparationQueue
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerCodecForcePolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualHdrCapabilities
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualHdrConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualHdrPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSrConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ReflectAccess
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.InjectedUiLocale
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.makeAccessible
import io.github.jichuo1.meguviz.android.extensions.toast
import java.io.File
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.util.Collections
import java.util.WeakHashMap
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostReceiptWire

/**
 * 主播放器插帧。只接管主播放器设置给 IjkMediaPlayer 的显示 Surface 所对应的视频解码器；
 * 广告、开屏、动图、编辑器等其他 ijk/MediaCodec 使用者不受影响。
 *
 * 真机：coreV2 主播放器的 IjkMediaPlayer 与 MediaCodec 运行在独立进程 tv.danmaku.bili:ijkservice
 * （清单中该进程只承载 IjkMediaPlayerService），Surface 经 Binder 传入后由
 * services.IjkMediaPlayerClient.setSurface 直接交给原生 _setVideoSurface；广告/开屏在主进程本地创建播放器。
 * 真机还表明：解码器 configure 拿到的是主进程 TextureView 的 SurfaceTexture，并不经过上述 Java 设置器。
 * 因此在该专用进程里，凡带 Surface 的视频解码器 configure 都视为主播放器（仍受加密、尺寸、准入约束），
 * 引擎在进程启动后即预热；主进程仍只认 IjkMediaPlayAdapter 设置的 Surface。
 *
 * 启用条件：用户开关且 [FrameInterpolationEntryGate.entryOpen]（原生库、模型、能力与媒体准入仍在播放时逐次检查，任一不满足即保持原生输出）。
 * 仅 debug 验证构建额外允许：宿主外部私有目录存在 innocent-frame-verify/enable 标记时在该进程启用，
 * 模型同样只从该目录按固定哈希读取，不随包分发。
 */
internal class FrameInterpolationFeatureInstaller(
    private val enabled: Boolean,
    private val verificationAllowed: Boolean,
    private val moduleApk: File?,
    /** 打开模块写入的 LSPosed 远程文件（模型）；null 时只能使用调试验证目录。 */
    private val remoteFile: ((String) -> android.os.ParcelFileDescriptor?)? = null,
    /** 用户设置的补帧帧率上限；实际目标还受系统实际刷新与本机能力约束（[FrameRateTarget]）。 */
    private val maxFps: Int = 60,
    /** 「插帧状态提示」：每个视频提示插帧是否生效与补帧目标帧率。 */
    private val statusToast: Boolean = false,
    /** 仅关闭模块自己的自动温度暂停，不改变系统温控或其他准入条件。 */
    private val disableThermalControl: Boolean = false,
    /** 开启后锁定「插帧方式」，不跨方式或按帧数门槛自动回退。 */
    private val forceMode: Boolean = false,
    /** 指定的插帧方式（"" / "qcom" / "rife"）。 */
    private val forcedMode: String = FrameInterpolationMode.AUTO_DEFAULT,
    /** 本体内置纯 GLES 3.0 超分与时域抗闪配置（独立生效，亦可与插帧零拷贝 FBO 串联）。 */
    private val srConfig: VisualSrConfig = VisualSrConfig.DISABLED,
    /** 本体内置自动 HDR（10-bit PQ/HLG 直出 + 局部防过曝）配置（独立生效，亦可与超分、插帧零拷贝串联）。 */
    private val hdrConfig: VisualHdrConfig = VisualHdrConfig.DISABLED
) : FeatureInstaller {
    override val id: String = ID
    private val interpolationRequested: Boolean get() = enabled || verificationAllowed
    private val anyVisualEnabled: Boolean get() = enabled || srConfig.enabled || hdrConfig.enabled
    override val capabilityIds: List<String>
        get() = buildList {
            if (interpolationRequested) add(ID)
            if (srConfig.enabled) add(SR_ID)
            if (hdrConfig.enabled) add(HDR_ID)
        }

    private val mainSurfaces = FrameSurfaceOwnership<Any, Surface>(surfaceValid = Surface::isValid)
    /** 主进程 IjkMediaPlayerLocalService（9.20+ 切回主进程承载主播放器）的客户端 Surface 追踪，与广告/开屏本地 IjkMediaPlayer 隔离。 */
    private val localClientSurfaces = FrameSurfaceOwnership<Any, Surface>(surfaceValid = Surface::isValid)
    /** 经 `IjkMediaPlayerClient.setExternalRenderSurface` / `setExternalRenderInternalSurface` 精确登记的外置渲染 Surface。 */
    private val externalRenderSurfaces = Collections.synchronizedMap(WeakHashMap<Surface, Boolean>())
    /** 仅开启超分或自动 HDR 时记录 `Surface(SurfaceTexture)` 映射，供外置渲染判定与尺寸调整。 */
    private val surfaceTextures = Collections.synchronizedMap(WeakHashMap<Surface, WeakReference<SurfaceTexture>>())
    /** 仅开启自动 HDR 时按需登记原生 `SurfaceVideoRenderLayer`（`SurfaceView`）与其底层 `Surface` 映射。 */
    private val surfaceViews by lazy {
        Collections.synchronizedMap(WeakHashMap<Surface, WeakReference<SurfaceView>>())
    }
    /** 跨进程 `:ijkservice` 场景下主进程直管 `SurfaceView` 的 API 35+ headroom 状态记录。 */
    private val surfaceViewHeadrooms by lazy {
        Collections.synchronizedMap(WeakHashMap<SurfaceView, Float>())
    }
    /** 主进程已归属主播放器的本地 `IjkMediaPlayer` 实例，防止误改广告/开屏播放器选项。 */
    private val mainPlayerOptionOwners by lazy {
        Collections.synchronizedMap(WeakHashMap<Any, Boolean>())
    }
    /** 已观察到原生 HDR 选项（`hdr-video-type != 0`）的播放器实例，跳过 `_setOption` 竞速改写。 */
    private val nativeHdrOptionOwners by lazy {
        Collections.synchronizedMap(WeakHashMap<Any, Boolean>())
    }
    private val bridges = Collections.synchronizedMap(WeakHashMap<MediaCodec, FramePlaybackBridge>())
    private val audioTracks = Collections.synchronizedMap(WeakHashMap<AudioTrack, FrameAudioDelay>())
    @Volatile private var lastValidPcmAudioNs = 0L
    private val inMainDisplay = FrameCallScope()
    private val inMainOp = FrameCallScope()
    private val inConfigure = FrameCallScope()
    private val changingOutput = FrameCallScope()
    private val decoderGeneration = FrameDecoderGeneration<MediaCodec>()
    private val activationScheduled = java.util.concurrent.atomic.AtomicBoolean()
    private val pendingDrainScheduled = java.util.concurrent.atomic.AtomicBoolean()
    private val activationExecutor = HostReceiptWire.executor("bil-frame-activation")
    private val providerRefresh = MediaPreparationQueue<FrameRifePluginProvider?>(activationExecutor) {
        log("plugin.refresh.skip", "queue")
    }
    private val mediaRetryHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private val writingSilence = ThreadLocal<Boolean>()
    private val playerClocks = FramePlayerClockProbe(::log, ::clockProbeEnabled)
    @Volatile private var audioDelayUs = 0L
    @Volatile private var active: Boolean? = null
    @Volatile private var nativeOnly = false
    @Volatile private var gpuDiagnostics = false
    private data class ProviderRoutes(
        val provider: FrameRifePluginProvider?,
        val value: FramePlaybackRoutes,
        val probeVerified: Boolean = true
    )

    @Volatile private var providerRoutes: ProviderRoutes? = null
    @Volatile private var unverifiedReprobeAction: ((FrameRifePluginProvider) -> Unit)? = null
    private val unverifiedReprobeLock = Any()
    private var unverifiedReprobeProvider: FrameRifePluginProvider? = null
    private var unverifiedReprobeAttempts = 0
    private var lastUnverifiedReprobeNs = 0L
    private val routes: FramePlaybackRoutes?
        get() = providerRoutes?.takeIf {
            it.value.rife == null || it.provider === FrameInterpolationProviderBridge.activeProvider()
        }?.value
    private var playerProcess = false
    private lateinit var environment: HookEnvironment
    private val displayRequests = Collections.synchronizedMap(WeakHashMap<Activity, DisplayRequestBaseline>())
    private val displayProbes = Collections.synchronizedMap(WeakHashMap<Activity, AutoCloseable>())
    /** 已接管解码器的 configure 参数：实测系统刷新低于目标时按新上限重新接管。 */
    private val configured = Collections.synchronizedMap(WeakHashMap<MediaCodec, PendingDecoder>())
    /** 先 configure(format, null, ...) 后通过 setOutputSurface(surface) 延迟绑定显示的视频解码器。 */
    private val deferredSurface = Collections.synchronizedMap(WeakHashMap<MediaCodec, DeferredCodec>())
    /** 本进程实测到的系统实际刷新上限（帧率上限自适应）；会随新视频会话与显示模式变化重置，null 表示未发现限制。 */
    @Volatile private var displayLimit: Float? = null
    private val displayListenerRegistered = java.util.concurrent.atomic.AtomicBoolean(false)
    private val hdrDisplayListenerRegistered = java.util.concurrent.atomic.AtomicBoolean(false)
    private val pluginListenerRegistered = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var activeDisplayId: Int = android.view.Display.DEFAULT_DISPLAY
    @Volatile private var lastObservedRotation: Int = -1
    private val lastObservedModes = LinkedHashMap<Int, Pair<Int, Float>>()

    /** Explicit debug opt-in, shared by the UI and dedicated decoder processes. */
    private fun verificationTarget(): Int? {
        if (!verificationAllowed) return null
        val external = ReflectAccess.currentApplication()?.getExternalFilesDir(null) ?: return null
        val directory = File(external, VERIFY_DIR)
        if (!File(directory, "enable").isFile) return null
        return runCatching { File(directory, "target-fps").takeIf { it.length() in 1..8 }
            ?.readText()?.trim()?.toIntOrNull() }.getOrNull()?.takeIf { it in setOf(60, 120) }
    }

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!anyVisualEnabled && !verificationAllowed) return skipped(environment, "disabled")
        if (environment.processName != MAIN_PROCESS && environment.processName != PLAYER_PROCESS) {
            return skipped(environment, "non-main-process")
        }
        val loader = environment.classLoader ?: return skipped(environment, "missing-class-loader")
        val apk = moduleApk ?: return skipped(environment, "missing-module-apk")
        ModuleNativeLoader.registerModuleApk(apk.path)
        this.environment = environment
        playerProcess = environment.processName == PLAYER_PROCESS
        val installApp = ReflectAccess.currentApplication()
        val hdrDisplaySupportedAtInstall = if (hdrConfig.enabled && installApp != null) {
            VisualHdrCapabilities.prewarmDisplaySupport(installApp, activeDisplayId)
        } else {
            hdrConfig.enabled
        }
        val hdrActiveAtInstall = hdrConfig.enabled && hdrDisplaySupportedAtInstall
        if (hdrConfig.enabled && !hdrActiveAtInstall) {
            environment.capabilityEvidence?.invoke(HDR_ID, FeatureInstallResult.Skipped("not-applicable-host"))
            if (!interpolationRequested && !srConfig.enabled) {
                environment.reportStatus(HDR_STATUS, "not-applicable-host")
                log("hdr.skip", "not-applicable-host process=${environment.processName}")
                return FeatureInstallResult.Skipped("not-applicable-host")
            }
        }
        val adapter = KavaMemberLookup.classOrNull(loader, ADAPTER)
        if (adapter == null && !playerProcess) return skipped(environment, "missing-adapter")
        val player = KavaMemberLookup.classOrNull(loader, PLAYER)
            ?: return skipped(environment, "missing-player")
        var hooks = 0
        val installedRoles = HashSet<String>()
        fun hook(name: String, block: () -> Unit) {
            if (runCatching(block).onFailure { environment.logError("$ID.$name", it.javaClass.simpleName) }.isSuccess) {
                hooks++
                installedRoles += name
            }
        }
        val registrar = environment.registrar
        // 帧率上限高于 60 时仅在插帧开启（或调试验证）下请求窗口高刷，纯超分模式严格隔离。
        if (((enabled && maxFps > 60) || verificationAllowed) && !playerProcess) {
            // A TextureView is consumed by the host UI, so a producer-only Surface vote is insufficient.
            // Public, window-scoped request; restore the host's original values when it leaves playback.
            hook("display.resume") {
                registrar.exact("$ID.display.resume", Activity::class.java, "onResume") {
                    after {
                        val activity = instance as? Activity ?: return@after
                        if (activity.isDestroyed || activity.isFinishing) return@after
                        if (!isRefreshRateRequestActivity(activity.javaClass.name)) return@after
                        val target = verificationTarget() ?: maxFps.takeIf { enabled && it > 60 } ?: return@after
                        val window = activity.window ?: return@after
                        val attributes = window.attributes
                        val display = currentDisplay(activity)
                        val currentMode = display?.mode
                        val supportedModes = display?.supportedModes
                        val currentKey = if (display != null && currentMode != null) {
                            DisplayRequestKey(display.displayId, currentMode.physicalWidth, currentMode.physicalHeight)
                        } else null
                        if (display != null) activeDisplayId = display.displayId
                        val targetModeId = if (currentMode != null && supportedModes != null) {
                            selectPreferredDisplayModeId(
                                supportedModes.map {
                                    DisplayModeCandidate(
                                        it.modeId,
                                        it.physicalWidth,
                                        it.physicalHeight,
                                        it.refreshRate
                                    )
                                },
                                currentMode.physicalWidth,
                                currentMode.physicalHeight,
                                target
                            )
                        } else {
                            0
                        }
                        val targetRefreshRate = target.toFloat()
                        val decor = if (android.os.Build.VERSION.SDK_INT >= 35) window.decorView else null
                        val currentRequestedFrameRate = if (android.os.Build.VERSION.SDK_INT >= 35) decor?.requestedFrameRate else null
                        val targetRequestedFrameRate = if (android.os.Build.VERSION.SDK_INT >= 35) targetRefreshRate else null
                        val supportedModeIds = supportedModes?.map { it.modeId }?.toSet().orEmpty()
                        val existing = synchronized(displayRequests) { displayRequests[activity] }
                        val plan = DisplayRequestPolicy.planResume(
                            existing = existing,
                            currentKey = currentKey,
                            currentModeId = attributes.preferredDisplayModeId,
                            currentRefreshRate = attributes.preferredRefreshRate,
                            currentRequestedFrameRate = currentRequestedFrameRate,
                            targetModeId = targetModeId,
                            targetRefreshRate = targetRefreshRate,
                            targetRequestedFrameRate = targetRequestedFrameRate,
                            supportedModeIds = supportedModeIds
                        )
                        synchronized(displayRequests) { displayRequests[activity] = plan.baseline }
                        if (plan.writeWindowAttributes) {
                            attributes.preferredDisplayModeId = targetModeId
                            attributes.preferredRefreshRate = targetRefreshRate
                            runCatching { window.attributes = attributes }
                                .onFailure { log("display.request.failed", it.javaClass.simpleName) }
                        }
                        if (plan.writeRequestedFrameRate && android.os.Build.VERSION.SDK_INT >= 35 && decor != null) {
                            runCatching { decor.requestedFrameRate = targetRefreshRate }
                                .onFailure { log("display.frame_rate.failed", it.javaClass.simpleName) }
                        }
                        if (existing == null || plan.displayChanged || plan.writeWindowAttributes) {
                            resetDisplayLimit("display.resume")
                        }
                        displayProbes.remove(activity)?.let { runCatching { it.close() } }
                        if (verificationAllowed) runCatching {
                            val probe = KavaMemberLookup.classOrNull(
                                FrameInterpolationFeatureInstaller::class.java.classLoader,
                                "com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameHostDisplayProbe"
                            ) ?: return@runCatching null
                            KavaMemberLookup.publicMethodOrNull(
                                probe,
                                "acquire",
                                Activity::class.java,
                                Int::class.javaPrimitiveType!!
                            )?.invoke(null, activity, target) as? AutoCloseable
                        }.onSuccess { if (it != null) displayProbes[activity] = it }
                            .onFailure { log("display.probe", it.cause?.toString() ?: it.toString()) }
                        if (plan.writeWindowAttributes || plan.writeRequestedFrameRate || plan.displayChanged) {
                            log("display.request", "$target mode=$targetModeId")
                        }
                    }
                }
            }
            hook("display.pause") {
                registrar.exact("$ID.display.pause", Activity::class.java, "onPause") {
                    after {
                        val activity = instance as? Activity ?: return@after
                        displayProbes.remove(activity)?.let { runCatching { it.close() } }
                        val previous = synchronized(displayRequests) { displayRequests.remove(activity) } ?: return@after
                        if (activity.isDestroyed) return@after
                        activity.window?.let { window ->
                            val attributes = window.attributes
                            val display = currentDisplay(activity)
                            val currentMode = display?.mode
                            val currentKey = if (display != null && currentMode != null) {
                                DisplayRequestKey(display.displayId, currentMode.physicalWidth, currentMode.physicalHeight)
                            } else null
                            val decor = if (android.os.Build.VERSION.SDK_INT >= 35) window.peekDecorView() else null
                            val currentRequestedFrameRate = if (android.os.Build.VERSION.SDK_INT >= 35) decor?.requestedFrameRate else null
                            val plan = DisplayRequestPolicy.planPause(
                                baseline = previous,
                                currentKey = currentKey,
                                currentModeId = attributes.preferredDisplayModeId,
                                currentRefreshRate = attributes.preferredRefreshRate,
                                currentRequestedFrameRate = currentRequestedFrameRate
                            )
                            if (plan.writeWindowAttributes) {
                                attributes.preferredDisplayModeId = plan.restoreModeId
                                attributes.preferredRefreshRate = plan.restoreRefreshRate
                                runCatching { window.attributes = attributes }
                                    .onFailure { log("display.release.failed", it.javaClass.simpleName) }
                            }
                            val restoreFrameRate = plan.restoreRequestedFrameRate
                            if (plan.writeRequestedFrameRate && restoreFrameRate != null && android.os.Build.VERSION.SDK_INT >= 35 && decor != null) {
                                runCatching { decor.requestedFrameRate = restoreFrameRate }
                                    .onFailure { log("display.release_rate.failed", it.javaClass.simpleName) }
                            }
                            if (plan.writeWindowAttributes || plan.writeRequestedFrameRate) {
                                log("display.release", activity.javaClass.simpleName)
                            }
                        }
                    }
                }
            }
        }
        if (adapter != null) {
            hook("display") {
                val videoDisplay = KavaMemberLookup.classOrNull(loader, "tv.danmaku.videoplayer.coreV2.VideoDisplay")
                    ?: throw ClassNotFoundException("tv.danmaku.videoplayer.coreV2.VideoDisplay")
                registrar.exact("$ID.display", adapter, "setVideoDisPlay", videoDisplay) {
                    before { inMainDisplay.enter() }
                    after { inMainDisplay.leave() }
                }
            }
            hook("op") {
                val ops = KavaMemberLookup.classOrNull(loader, "tv.danmaku.videoplayer.coreV2.adapter.IMediaPlayAdapter\$Ops")
                    ?: throw ClassNotFoundException("tv.danmaku.videoplayer.coreV2.adapter.IMediaPlayAdapter\$Ops")
                registrar.exact("$ID.op", adapter, "invokeOp", ops, Any::class.java) {
                    before { inMainOp.enter() }
                    after { inMainOp.leave() }
                }
            }
        }
        var hdrHooksComplete = !hdrActiveAtInstall
        if (hdrActiveAtInstall) {
            hdrHooksComplete = installHdrRenderLayerHooks(environment, registrar, ::hook)
        }
        runCatching {
            val contextImpl = KavaMemberLookup.classOrNull(loader, MEDIA_PLAY_CONTEXT) ?: return@runCatching
            val videoDisplay = KavaMemberLookup.classOrNull(loader, "tv.danmaku.videoplayer.coreV2.VideoDisplay") ?: return@runCatching
            if (KavaMemberLookup.methodOrNull(contextImpl, "setVideoDisPlay", videoDisplay) != null) {
                hook("context.display") {
                    registrar.exact("$ID.context.display", contextImpl, "setVideoDisPlay", videoDisplay) {
                        before { inMainDisplay.enter() }
                        after { inMainDisplay.leave() }
                    }
                }
            }
        }
        hook("surface") {
            registrar.exact("$ID.surface", player, "setSurface", Surface::class.java) {
                before {
                    val owner = instance ?: return@before
                    val surface = argOrNull(0) as? Surface
                    if (mainSurfaces.bind(owner, surface, playerProcess || inMainDisplay.active)) {
                        if (hdrActiveAtInstall && (playerProcess || inMainDisplay.active)) mainPlayerOptionOwners[owner] = true
                        log("surface.observed", "surface")
                        triggerActivate(apk)
                    } else {
                        log("surface.skip", "unowned_or_capacity")
                    }
                }
                after { if (hasThrowable) instance?.let(mainSurfaces::release) }
            }
        }
        hook("surface.holder") {
            registrar.exact("$ID.surface.holder", player, "setDisplay", SurfaceHolder::class.java) {
                before {
                    val owner = instance ?: return@before
                    val surface = (argOrNull(0) as? SurfaceHolder)?.surface
                    if (mainSurfaces.bind(owner, surface, playerProcess || inMainDisplay.active)) {
                        if (hdrActiveAtInstall && (playerProcess || inMainDisplay.active)) mainPlayerOptionOwners[owner] = true
                        log("surface.observed.holder", "holder")
                        triggerActivate(apk)
                    } else {
                        log("surface.skip.holder", "unowned_or_capacity")
                    }
                }
                after { if (hasThrowable) instance?.let(mainSurfaces::release) }
            }
        }
        if (KavaMemberLookup.methodOrNull(player, "setDisplayForSurfaceHandover", SurfaceHolder::class.java) != null) {
            hook("surface.handover") {
                registrar.exact("$ID.surface.handover", player, "setDisplayForSurfaceHandover", SurfaceHolder::class.java) {
                    before {
                        val owner = instance ?: return@before
                        val surface = (argOrNull(0) as? SurfaceHolder)?.surface
                        if (mainSurfaces.bind(owner, surface, playerProcess || inMainDisplay.active)) {
                            if (hdrActiveAtInstall && (playerProcess || inMainDisplay.active)) mainPlayerOptionOwners[owner] = true
                            log("surface.observed.handover", "handover")
                            triggerActivate(apk)
                        } else {
                            log("surface.skip.handover", "unowned_or_capacity")
                        }
                    }
                    after { if (hasThrowable) instance?.let(mainSurfaces::release) }
                }
            }
        }
        hook("surface.release") {
            registrar.exact("$ID.surface.release", player, "release") {
                before {
                    instance?.let { owner ->
                        mainSurfaces.release(owner)
                        if (hdrActiveAtInstall) {
                            mainPlayerOptionOwners.remove(owner)
                            nativeHdrOptionOwners.remove(owner)
                        }
                    }
                }
            }
        }
        for (resetMethod in listOf("reset", "syncReset")) {
            if (KavaMemberLookup.methodOrNull(player, resetMethod) == null) continue
            hook("surface.$resetMethod") {
                registrar.exact("$ID.surface.$resetMethod", player, resetMethod) {
                    before {
                        instance?.let { owner ->
                            mainSurfaces.release(owner)
                            if (hdrActiveAtInstall) {
                                mainPlayerOptionOwners.remove(owner)
                                nativeHdrOptionOwners.remove(owner)
                            }
                        }
                    }
                }
            }
        }
        val client = KavaMemberLookup.classOrNull(loader, CLIENT)
        if (client != null) {
            if (verificationAllowed) hook("clock.client") {
                KavaMemberLookup.declaredConstructors(client).forEach { constructor ->
                    registrar.constructor("$ID.clock.client", constructor) {
                        after { if (!hasThrowable) instance?.let { if (clockProbeEnabled() && activate(apk)) playerClocks.attach(it) } }
                    }
                }
                registrar.all("$ID.clock.event", CLIENT, "eventHandlerForClient") {
                    before {
                        if (argOrNull(0) == 300 || argOrNull(0) == 1300) {
                            if (!clockProbeEnabled()) return@before
                            instance?.let(playerClocks::attach)
                            log("clock.event", "client=${System.identityHashCode(instance)} what=${argOrNull(0)} rate=${argOrNull(1)} position=${argOrNull(2)} " +
                                "stamp=${argOrNull(3)} elapsed=${android.os.SystemClock.elapsedRealtime()} " +
                                "uptime=${android.os.SystemClock.uptimeMillis()} nanoMs=${System.nanoTime() / 1_000_000}")
                        }
                    }
                }
            }
            // setSurface 与外部渲染等路径最终都进入原生 _setVideoSurface；两处都登记，重复登记无副作用。
            // 主进程只写入 localClientSurfaces，避免与 IjkMediaPlayer 重复写入 mainSurfaces 导致同 Surface 双 owner 破坏倍速识别。
            for (method in listOf("setSurface", "_setVideoSurface")) hook("client.$method") {
                registrar.exact("$ID.client.$method", client, method, Surface::class.java) {
                    before {
                        val surface = argOrNull(0) as? Surface
                        val owner = instance ?: return@before
                        val bound = if (playerProcess) mainSurfaces.bind(owner, surface, true)
                        else localClientSurfaces.bind(owner, surface, true)
                        if (bound && surface != null) {
                            triggerActivate(apk)
                        }
                    }
                    after {
                        if (hasThrowable) instance?.let {
                            if (playerProcess) mainSurfaces.release(it) else localClientSurfaces.release(it)
                        }
                    }
                }
            }
            // 9.16.1+ SurfaceHandover 通过 IjkMediaPlayerClient.setOutputSurface / _setOutputSurface 绕过旧 setSurface 入口。
            for (method in listOf("setOutputSurface", "_setOutputSurface")) {
                if (KavaMemberLookup.methodOrNull(client, method, Surface::class.java) == null) continue
                hook("client.$method") {
                    registrar.exact("$ID.client.$method", client, method, Surface::class.java) {
                        before {
                            val surface = argOrNull(0) as? Surface
                            val owner = instance ?: return@before
                            val bound = if (playerProcess) mainSurfaces.bind(owner, surface, true)
                            else localClientSurfaces.bind(owner, surface, true)
                            if (bound && surface != null) {
                                log("client.observed.$method", "surface")
                                triggerActivate(apk)
                            }
                        }
                        after {
                            if (hasThrowable) instance?.let {
                                if (playerProcess) mainSurfaces.release(it) else localClientSurfaces.release(it)
                            }
                        }
                    }
                }
            }
            // 8.84–9.25 全版本 IjkExternalRenderThread 经外置渲染器路径传入的双 Surface（显示面 + 离屏 SurfaceTexture 面）精确登记。
            for (method in listOf("setExternalRenderSurface", "_setExternalRenderSurface")) {
                if (KavaMemberLookup.methodOrNull(client, method, Surface::class.java, Surface::class.java) == null) continue
                hook("client.$method") {
                    registrar.exact("$ID.client.$method", client, method, Surface::class.java, Surface::class.java) {
                        before {
                            val first = argOrNull(0) as? Surface
                            val second = argOrNull(1) as? Surface
                            val owner = instance ?: return@before
                            val primary = first ?: second
                            val bound = if (playerProcess) mainSurfaces.bind(owner, primary, true)
                            else localClientSurfaces.bind(owner, primary, true)
                            var externalBound = false
                            if (first != null) {
                                externalRenderSurfaces[first] = true
                                externalBound = true
                            }
                            if (second != null) {
                                externalRenderSurfaces[second] = true
                                externalBound = true
                            }
                            if ((bound || externalBound) && primary != null) {
                                log("client.observed.$method", "external_render dual=${first != null && second != null}")
                                triggerActivate(apk)
                            }
                        }
                        after {
                            if (hasThrowable) {
                                (argOrNull(0) as? Surface)?.let(externalRenderSurfaces::remove)
                                (argOrNull(1) as? Surface)?.let(externalRenderSurfaces::remove)
                                instance?.let {
                                    if (playerProcess) mainSurfaces.release(it) else localClientSurfaces.release(it)
                                }
                            }
                        }
                    }
                }
            }
            if (KavaMemberLookup.methodOrNull(client, "setExternalRenderInternalSurface", Surface::class.java) != null) {
                hook("client.setExternalRenderInternalSurface") {
                    registrar.exact("$ID.client.setExternalRenderInternalSurface", client, "setExternalRenderInternalSurface", Surface::class.java) {
                        before {
                            val surface = argOrNull(0) as? Surface
                            val owner = instance ?: return@before
                            val bound = if (playerProcess) mainSurfaces.bind(owner, surface, true)
                            else localClientSurfaces.bind(owner, surface, true)
                            if (surface != null) externalRenderSurfaces[surface] = true
                            if ((bound || surface != null) && surface != null) {
                                log("client.observed.setExternalRenderInternalSurface", "external_render")
                                triggerActivate(apk)
                            }
                        }
                        after {
                            if (hasThrowable) {
                                (argOrNull(0) as? Surface)?.let(externalRenderSurfaces::remove)
                                instance?.let {
                                    if (playerProcess) mainSurfaces.release(it) else localClientSurfaces.release(it)
                                }
                            }
                        }
                    }
                }
            }
            hook("client.release") {
                registrar.exact("$ID.client.release", client, "release") {
                    before {
                        val owner = instance ?: return@before
                        if (playerProcess) mainSurfaces.release(owner) else localClientSurfaces.release(owner)
                        if (hdrActiveAtInstall) nativeHdrOptionOwners.remove(owner)
                        if (verificationAllowed) playerClocks.remove(owner)
                    }
                }
            }
            for (resetMethod in listOf("reset", "_reset")) {
                if (KavaMemberLookup.methodOrNull(client, resetMethod) == null) continue
                hook("client.$resetMethod") {
                    registrar.exact("$ID.client.$resetMethod", client, resetMethod) {
                        before {
                            val owner = instance ?: return@before
                            if (playerProcess) mainSurfaces.release(owner) else localClientSurfaces.release(owner)
                            if (hdrActiveAtInstall) nativeHdrOptionOwners.remove(owner)
                        }
                    }
                }
            }
            hook("client.speed") {
                registrar.exact("$ID.client.speed", client, "setPropertyFloat", Int::class.javaPrimitiveType!!, Float::class.javaPrimitiveType!!) {
                    after {
                        if (hasThrowable || argOrNull(0) != IJK_PLAYBACK_RATE) return@after
                        val owner = instance ?: return@after
                        val rate = argOrNull(1) as? Float ?: return@after
                        if (playerProcess) mainSurfaces.updateSpeed(owner, rate, allowNew = true)
                        else localClientSurfaces.updateSpeed(owner, rate, allowNew = true)
                    }
                }
            }
        }
        hook("speed") {
            registrar.exact("$ID.speed", player, "setSpeed", Float::class.javaPrimitiveType!!) {
                after {
                    if (hasThrowable || !inMainOp.active) return@after
                    val owner = instance ?: return@after
                    val rate = argOrNull(0) as? Float ?: return@after
                    mainSurfaces.updateSpeed(owner, rate, allowNew = true)
                }
            }
        }
        if (srConfig.enabled || hdrActiveAtInstall) {
            try {
                val stCtor = KavaMemberLookup.declaredConstructors(Surface::class.java)
                    .firstOrNull { it.parameterTypes.size == 1 && it.parameterTypes[0] == SurfaceTexture::class.java }
                if (stCtor != null) {
                    registrar.constructor("$ID.surface.texture_ctor", stCtor) {
                        after {
                            if (hasThrowable) return@after
                            val surface = instance as? Surface ?: return@after
                            val st = argOrNull(0) as? SurfaceTexture ?: return@after
                            surfaceTextures[surface] = WeakReference(st)
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        hook("configure") {
            val shapes = KavaMemberLookup.declaredMethods(MediaCodec::class.java) { it.name == "configure" }
                .mapNotNull { method ->
                    FrameCodecConfigureShape.cryptoIndex(method.parameterTypes.map { it.name })?.let { method to it }
                }.toMap()
            check(shapes.isNotEmpty())
            registrar.all("$ID.configure", MediaCodec::class.java.name, "configure") {
                before {
                    // Public MediaCodec.configure(...) delegates to a private 5-arg configure(...) overload on
                    // the same codec. Ignore nested calls so they cannot detach the outer registration.
                    if (inConfigure.active) return@before
                    val codec = instance as? MediaCodec ?: return@before
                    inConfigure.enter()
                    setObjectExtra(CONFIGURE_SCOPE, java.lang.Boolean.TRUE)
                    try {
                        // A reconfigure may move a previously owned codec to an ineligible display or encoder.
                        if (configured.containsKey(codec)) detachDecoder(codec)?.close()
                        else if (deferredSurface.containsKey(codec)) detachDecoder(codec)?.close()
                        log("configure.seen", "observed")
                        val cryptoIndex = (method as? java.lang.reflect.Method)?.let { shapes[it] }
                            ?: run { log("configure.skip.abi", "unsupported"); return@before }
                        val flags = (argOrNull(if (cryptoIndex == 2) 3 else 2) as? Int) ?: return@before
                        if (flags and MediaCodec.CONFIGURE_FLAG_ENCODE != 0) {
                            log("configure.skip.encoder", "encoder"); return@before
                        }
                        val format = argOrNull(0) as? MediaFormat ?: run { log("configure.skip.format", "missing"); return@before }
                        if (nativeOnly) return@before
                        val mime = runCatching { format.getString(MediaFormat.KEY_MIME) }.getOrNull()
                            ?: run { log("configure.skip.mime", "missing"); return@before }
                        if (!mime.startsWith("video/")) { log("configure.skip.mime", "non_video"); return@before }
                        val display = argOrNull(1) as? Surface
                        if (display == null) {
                            if (!activate(apk)) return@before
                            var previous: FramePlaybackBridge? = null
                            val ticket = decoderGeneration.begin(codec) {
                                previous = bridges.remove(codec); pending.remove(codec)
                                configured.remove(codec); deferredSurface.remove(codec)
                            }
                            previous?.let { audioDelayUs = 0L; it.close() }
                            setObjectExtra(CONFIGURE_TICKET, ticket)
                            val deferred = DeferredCodec(format, argOrNull(cryptoIndex), flags, ticket)
                            decoderGeneration.commit(codec, ticket) { deferredSurface[codec] = deferred }
                            log("configure.deferred", "await_surface")
                            return@before
                        }
                        if (!playerProcess && !mainSurfaces.contains(display)) {
                            val ownedExternal = externalRenderSurfaces.containsKey(display)
                            val ownedLocal = localClientSurfaces.contains(display) || localClientSurfacesActive()
                            if ((!ownedLocal && !ownedExternal) || !display.isValid) {
                                log("configure.skip.owner", "unowned_surface"); return@before
                            }
                            log(
                                if (ownedExternal) "configure.owned.external_render" else "configure.owned.local_service",
                                "video_decoder"
                            )
                        }
                        if (!activate(apk)) return@before
                        log("configure.owned", "video_decoder")
                        var previous: FramePlaybackBridge? = null
                        val ticket = decoderGeneration.begin(codec) {
                            previous = bridges.remove(codec); pending.remove(codec)
                            configured.remove(codec); deferredSurface.remove(codec)
                        }
                        previous?.let { audioDelayUs = 0L; it.close() }
                        resetDisplayLimit("configure")
                        setObjectExtra(CONFIGURE_TICKET, ticket)
                        val decoder = PendingDecoder(format, display, argOrNull(cryptoIndex), ticket, configureFlags = flags)
                        decoderGeneration.commit(codec, ticket) { configured[codec] = decoder }
                    } catch (failure: Throwable) {
                        inConfigure.leave()
                        setObjectExtra(CONFIGURE_SCOPE, null)
                        throw failure
                    }
                }
                after {
                    if (getObjectExtra(CONFIGURE_SCOPE) != java.lang.Boolean.TRUE) return@after
                    try {
                        // configure 失败时宿主会放弃这个解码器：立刻拆除，避免持有显示 Surface。
                        val ticket = getObjectExtra(CONFIGURE_TICKET) as? FrameDecoderGeneration.Ticket ?: return@after
                        if (hasThrowable) (instance as? MediaCodec)?.let {
                            detachDecoder(it, ticket)?.close()
                        }
                    } finally {
                        inConfigure.leave()
                    }
                }
            }
        }
        hook("start") {
            registrar.exact("$ID.start", MediaCodec::class.java, "start") {
                before {
                    (instance as? MediaCodec)?.let {
                        val ticket = configured[it]?.ticket ?: deferredSurface[it]?.ticket
                        if (ticket != null) setObjectExtra(CONFIGURE_TICKET, ticket)
                    }
                }
                after {
                    val codec = instance as? MediaCodec ?: return@after
                    val ticket = getObjectExtra(CONFIGURE_TICKET) as? FrameDecoderGeneration.Ticket ?: return@after
                    if (hasThrowable) detachDecoder(codec, ticket)?.close()
                    else decoderGeneration.commit(codec, ticket) {
                        val decoder = configured[codec]
                        if (decoder != null) {
                            if (!decoder.started) { decoder.started = true; awaitEngine(codec, decoder) }
                        } else {
                            deferredSurface[codec]?.started = true
                        }
                    }
                }
            }
        }
        hook("output.surface") {
            registrar.exact("$ID.output.surface", MediaCodec::class.java, "setOutputSurface", Surface::class.java) {
                before {
                    if (changingOutput.active) return@before
                    val codec = instance as? MediaCodec ?: return@before
                    val decoder = configured[codec]
                    if (decoder == null) {
                        val deferred = deferredSurface[codec] ?: return@before
                        setObjectExtra(DEFERRED_OUTPUT_BIND, deferred)
                        return@before
                    }
                    decoderGeneration.commit(codec, decoder.ticket) {
                        decoder.externalChanges++
                        if (decoder.externalChanges > 1) decoder.overlappingChanges = true
                        setObjectExtra(HOST_OUTPUT_CHANGE, decoder)
                        val requested = argOrNull(0) as? Surface ?: return@commit
                        val bridge = bridges[codec] ?: return@commit
                        val input = bridge.decoderInputFor(requested) ?: return@commit
                        setObjectExtra(HOST_OUTPUT_BORROW, bridge)
                        decoder.repeatedDisplay = true
                        args[0] = input
                    }
                }
                after {
                    val borrowed = getObjectExtra(HOST_OUTPUT_BORROW) as? FramePlaybackBridge
                    try {
                        val codec = instance as? MediaCodec ?: return@after
                        val previous = getObjectExtra(HOST_OUTPUT_CHANGE) as? PendingDecoder
                        if (previous != null) {
                            val changed = if (borrowed == null && !hasThrowable) argOrNull(0) as? Surface else null
                            finishHostOutputChange(codec, previous, changed)
                        } else if (!hasThrowable) {
                            val deferred = getObjectExtra(DEFERRED_OUTPUT_BIND) as? DeferredCodec ?: return@after
                            val surface = argOrNull(0) as? Surface ?: return@after
                            finishDeferredSurfaceBind(codec, deferred, surface, apk)
                        }
                    } finally {
                        borrowed?.finishDecoderInput()
                    }
                    if (hdrActiveAtInstall && !hasThrowable && borrowed != null) {
                        borrowed.onWindowGeometryChanged(argOrNull(0) as? Surface)
                    }
                }
            }
        }
        hook("flush") {
            registrar.exact("$ID.flush", MediaCodec::class.java, "flush") {
                before { (instance as? MediaCodec)?.let { bridges[it]?.onFlush() } }
            }
        }
        for (method in listOf("stop", "reset", "release")) hook(method) {
            registrar.exact("$ID.$method", MediaCodec::class.java, method) {
                before { (instance as? MediaCodec)?.let { setObjectExtra(STOP_BRIDGE, detachDecoder(it)) } }
                after { (getObjectExtra(STOP_BRIDGE) as? FramePlaybackBridge)?.close() }
            }
        }
        if (interpolationRequested) {
            hook("audio.ctor") { installAudio(registrar) }
        }
        // 专用播放进程：Application 就绪后立即决定是否启用并预热引擎，首个解码器 configure 时即可接管。
        if (playerProcess) environment.postToMain?.invoke { triggerActivate(apk) }
        val srComplete = FrameHookCoverage.complete(installedRoles, playerProcess, audioRequired = false)
        if (srConfig.enabled) {
            environment.capabilityEvidence?.invoke(SR_ID, FeatureInstallResult.Installed(hooks, complete = srComplete))
        }
        if (hdrActiveAtInstall) {
            environment.capabilityEvidence?.invoke(
                HDR_ID,
                FeatureInstallResult.Installed(hooks, complete = srComplete && hdrHooksComplete)
            )
        }
        if (!interpolationRequested) {
            if (srConfig.enabled) {
                environment.reportStatus(SR_STATUS, "installed:$hooks")
            }
            if (hdrActiveAtInstall) {
                environment.reportStatus(HDR_STATUS, "installed:$hooks")
            }
            log(
                if (srConfig.enabled) "sr.installed" else "hdr.installed",
                "hooks=$hooks complete=$srComplete hdrHooks=$hdrHooksComplete process=${environment.processName}"
            )
            return FeatureInstallResult.Skipped("interpolation_disabled")
        }
        environment.reportStatus(STATUS, "installed:$hooks")
        val complete = FrameHookCoverage.complete(installedRoles, playerProcess, audioRequired = true)
        log("installed", "hooks=$hooks complete=$complete process=${environment.processName}")
        return FeatureInstallResult.Installed(hooks, complete = complete)
    }

    /** ijk 经 J4A 用旧式 6 参构造创建 PCM 输出；现代播放器走 AudioAttributes 5 参构造或 AudioTrack.Builder.build()，均纳入音画补偿。 */
    private fun installAudio(registrar: com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookRegistrar) {
        val int = Int::class.javaPrimitiveType!!
        val constructor = AudioTrack::class.java.getConstructor(int, int, int, int, int, int)
        registrar.constructor("$ID.audio.ctor", constructor) {
            after {
                if (hasThrowable) return@after
                val track = instance as? AudioTrack ?: return@after
                val streamType = (argOrNull(0) as? Int) ?: return@after
                val rate = (argOrNull(1) as? Int) ?: return@after
                val channels = Integer.bitCount((argOrNull(2) as? Int) ?: return@after)
                val encoding = (argOrNull(3) as? Int) ?: return@after
                val initialized = track.state == AudioTrack.STATE_INITIALIZED
                val offloaded = initialized &&
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q &&
                    track.isOffloadedPlayback
                if (!canRegisterAudioTrack(
                        initialized = initialized,
                        offloaded = offloaded,
                        usage = null,
                        streamType = streamType,
                        encoding = encoding,
                        channels = channels,
                        sampleRate = rate
                    )
                ) return@after
                registerAudioTrackIfAbsent(track, rate, channels, encoding)
            }
        }
        runCatching {
            val sessionConstructor = AudioTrack::class.java.getConstructor(int, int, int, int, int, int, int)
            registrar.constructor("$ID.audio.ctor7", sessionConstructor) {
                after {
                    if (hasThrowable) return@after
                    val track = instance as? AudioTrack ?: return@after
                    val streamType = (argOrNull(0) as? Int) ?: return@after
                    val rate = (argOrNull(1) as? Int) ?: return@after
                    val channels = Integer.bitCount((argOrNull(2) as? Int) ?: return@after)
                    val encoding = (argOrNull(3) as? Int) ?: return@after
                    val initialized = track.state == AudioTrack.STATE_INITIALIZED
                    val offloaded = initialized &&
                        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q &&
                        track.isOffloadedPlayback
                    if (!canRegisterAudioTrack(
                            initialized = initialized,
                            offloaded = offloaded,
                            usage = null,
                            streamType = streamType,
                            encoding = encoding,
                            channels = channels,
                            sampleRate = rate
                        )
                    ) return@after
                    registerAudioTrackIfAbsent(track, rate, channels, encoding)
                }
            }
        }.onFailure { log("hook.missing", "audio.ctor7") }
        runCatching {
            val modernConstructor = AudioTrack::class.java.getConstructor(
                android.media.AudioAttributes::class.java,
                android.media.AudioFormat::class.java,
                int, int, int
            )
            registrar.constructor("$ID.audio.ctor.attrs", modernConstructor) {
                after {
                    if (hasThrowable) return@after
                    val track = instance as? AudioTrack ?: return@after
                    val attributes = argOrNull(0) as? android.media.AudioAttributes ?: return@after
                    val format = argOrNull(1) as? android.media.AudioFormat ?: return@after
                    val initialized = track.state == AudioTrack.STATE_INITIALIZED
                    val offloaded = initialized &&
                        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q &&
                        track.isOffloadedPlayback
                    @Suppress("DEPRECATION")
                    val streamType = track.streamType
                    if (!canRegisterAudioTrack(
                            initialized = initialized,
                            offloaded = offloaded,
                            usage = attributes.usage,
                            streamType = streamType,
                            encoding = format.encoding,
                            channels = format.channelCount,
                            sampleRate = format.sampleRate
                        )
                    ) return@after
                    registerAudioTrackIfAbsent(track, format.sampleRate, format.channelCount, format.encoding)
                }
            }
        }.onFailure { log("hook.missing", "audio.ctor.attrs") }
        runCatching {
            registrar.exact("$ID.audio.builder", AudioTrack.Builder::class.java, "build") {
                after {
                    if (hasThrowable) return@after
                    val track = result as? AudioTrack ?: return@after
                    val initialized = track.state == AudioTrack.STATE_INITIALIZED
                    val offloaded = initialized &&
                        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q &&
                        track.isOffloadedPlayback
                    val usage = if (initialized && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        runCatching { track.audioAttributes.usage }.getOrNull()
                    } else null
                    @Suppress("DEPRECATION")
                    val streamType = runCatching { track.streamType }.getOrDefault(android.media.AudioManager.STREAM_MUSIC)
                    val format = runCatching { track.format }.getOrNull()
                    val encoding = format?.encoding ?: track.audioFormat
                    val channels = format?.channelCount ?: track.channelCount
                    val rate = format?.sampleRate ?: track.sampleRate
                    if (!canRegisterAudioTrack(
                            initialized = initialized,
                            offloaded = offloaded,
                            usage = usage,
                            streamType = streamType,
                            encoding = encoding,
                            channels = channels,
                            sampleRate = rate
                        )
                    ) return@after
                    registerAudioTrackIfAbsent(track, rate, channels, encoding)
                }
            }
        }.onFailure { log("hook.missing", "audio.builder") }
        installAudioClock(registrar)
        val bytes = ByteArray::class.java
        for (parameters in listOf(arrayOf(bytes, int, int), arrayOf(bytes, int, int, int))) {
            registrar.exact("$ID.audio.write${parameters.size}", AudioTrack::class.java, "write", *parameters) {
                before {
                    val track = instance as? AudioTrack ?: return@before
                    val delay = audioTracks[track] ?: return@before
                    lastValidPcmAudioNs = System.nanoTime()
                    // 只有找不到 ijk 读取的时钟接口时才退回写静音：静音占用固定大小的 AudioTrack 缓冲并扰动 ijk 时钟，
                    // 宿主内真机 A/B 证实会造成音频卡顿与视频顿挫。
                    if (audioMode != AudioMode.SILENCE || writingSilence.get() == true) return@before
                    delay.setTargetDelayUs(audioDelayUs)
                    val offset = (argOrNull(1) as? Int) ?: return@before
                    val size = (argOrNull(2) as? Int) ?: return@before
                    val plan = delay.onWrite(size)
                    if (plan.silenceBytes > 0) {
                        writingSilence.set(true)
                        try { track.write(ByteArray(plan.silenceBytes), 0, plan.silenceBytes, AudioTrack.WRITE_BLOCKING) }
                        finally { writingSilence.remove() }
                    }
                    if (plan.dropBytes > 0) {
                        // 整段被追回：不调用原方法，向宿主报告全部写入，宿主自身的计数保持不变。
                        if (plan.dropBytes >= size) { result = size; return@before }
                        setObjectExtra(DROPPED, plan.dropBytes)
                        args[1] = offset + plan.dropBytes
                        args[2] = size - plan.dropBytes
                    }
                }
                after {
                    val dropped = getObjectExtra(DROPPED) as? Int ?: return@after
                    val written = result as? Int ?: return@after
                    if (written >= 0) result = written + dropped
                }
            }
        }
        val shorts = ShortArray::class.java
        for (parameters in listOf(arrayOf(shorts, int, int), arrayOf(shorts, int, int, int))) {
            runCatching {
                registrar.exact("$ID.audio.write.short${parameters.size}", AudioTrack::class.java, "write", *parameters) {
                    before {
                        val track = instance as? AudioTrack ?: return@before
                        val delay = audioTracks[track] ?: return@before
                        lastValidPcmAudioNs = System.nanoTime()
                        if (audioMode != AudioMode.SILENCE || writingSilence.get() == true) return@before
                        delay.setTargetDelayUs(audioDelayUs)
                        val offset = (argOrNull(1) as? Int) ?: return@before
                        val size = (argOrNull(2) as? Int) ?: return@before
                        val plan = delay.onWrite(size * 2)
                        val silenceShorts = plan.silenceBytes / 2
                        if (silenceShorts > 0) {
                            writingSilence.set(true)
                            try { track.write(ShortArray(silenceShorts), 0, silenceShorts, AudioTrack.WRITE_BLOCKING) }
                            finally { writingSilence.remove() }
                        }
                        val dropShorts = (plan.dropBytes / 2).coerceAtMost(size)
                        if (dropShorts > 0) {
                            if (dropShorts >= size) { result = size; return@before }
                            setObjectExtra(DROPPED, dropShorts)
                            args[1] = offset + dropShorts
                            args[2] = size - dropShorts
                        }
                    }
                    after {
                        val dropped = getObjectExtra(DROPPED) as? Int ?: return@after
                        val written = result as? Int ?: return@after
                        if (written >= 0) result = written + dropped
                    }
                }
            }.onFailure { log("hook.missing", "audio.write.short${parameters.size}") }
        }
        runCatching {
            registrar.exact("$ID.audio.write.float4", AudioTrack::class.java, "write", FloatArray::class.java, int, int, int) {
                before {
                    val track = instance as? AudioTrack ?: return@before
                    val delay = audioTracks[track] ?: return@before
                    lastValidPcmAudioNs = System.nanoTime()
                    if (audioMode != AudioMode.SILENCE || writingSilence.get() == true) return@before
                    delay.setTargetDelayUs(audioDelayUs)
                    val offset = (argOrNull(1) as? Int) ?: return@before
                    val size = (argOrNull(2) as? Int) ?: return@before
                    val plan = delay.onWrite(size * 4)
                    val silenceFloats = plan.silenceBytes / 4
                    if (silenceFloats > 0) {
                        writingSilence.set(true)
                        try { track.write(FloatArray(silenceFloats), 0, silenceFloats, AudioTrack.WRITE_BLOCKING) }
                        finally { writingSilence.remove() }
                    }
                    val dropFloats = (plan.dropBytes / 4).coerceAtMost(size)
                    if (dropFloats > 0) {
                        if (dropFloats >= size) { result = size; return@before }
                        setObjectExtra(DROPPED, dropFloats)
                        args[1] = offset + dropFloats
                        args[2] = size - dropFloats
                    }
                }
                after {
                    val dropped = getObjectExtra(DROPPED) as? Int ?: return@after
                    val written = result as? Int ?: return@after
                    if (written >= 0) result = written + dropped
                }
            }
        }.onFailure { log("hook.missing", "audio.write.float4") }
        val long = Long::class.javaPrimitiveType!!
        for (parameters in listOf(
            arrayOf(ByteBuffer::class.java, int, int),
            arrayOf(ByteBuffer::class.java, int, int, long)
        )) {
            runCatching {
                registrar.exact("$ID.audio.write.buffer${parameters.size}", AudioTrack::class.java, "write", *parameters) {
                    before {
                        val track = instance as? AudioTrack ?: return@before
                        val delay = audioTracks[track] ?: return@before
                        lastValidPcmAudioNs = System.nanoTime()
                        if (audioMode != AudioMode.SILENCE || writingSilence.get() == true) return@before
                        delay.setTargetDelayUs(audioDelayUs)
                        val buffer = argOrNull(0) as? ByteBuffer ?: return@before
                        val size = (argOrNull(1) as? Int) ?: return@before
                        val plan = delay.onWrite(size)
                        if (plan.silenceBytes > 0) {
                            writingSilence.set(true)
                            try {
                                track.write(ByteBuffer.allocateDirect(plan.silenceBytes), plan.silenceBytes, AudioTrack.WRITE_BLOCKING)
                            } finally {
                                writingSilence.remove()
                            }
                        }
                        val dropBytes = minOf(plan.dropBytes, size, buffer.remaining())
                        if (dropBytes > 0) {
                            buffer.position(buffer.position() + dropBytes)
                            if (dropBytes >= size) { result = size; return@before }
                            setObjectExtra(DROPPED, dropBytes)
                            args[1] = size - dropBytes
                        }
                    }
                    after {
                        val dropped = getObjectExtra(DROPPED) as? Int ?: return@after
                        val written = result as? Int ?: return@after
                        if (written >= 0) result = written + dropped
                    }
                }
            }.onFailure { log("hook.missing", "audio.write.buffer${parameters.size}") }
        }
        registrar.exact("$ID.audio.flush", AudioTrack::class.java, "flush") {
            before { (instance as? AudioTrack)?.let { audioTracks[it]?.onFlush() } }
        }
        runCatching {
            registrar.exact("$ID.audio.release", AudioTrack::class.java, "release") {
                after {
                    val track = instance as? AudioTrack ?: return@after
                    val removed = audioTracks.remove(track)
                    audioRates.remove(track)
                    if (removed != null) lastValidPcmAudioNs = System.nanoTime()
                }
            }
        }.onFailure { log("hook.missing", "audio.release") }
    }

    /**
     * 音画补偿改为平移 ijk 读取的音频时钟，不动音频数据：ijk 按 AudioTrack 回报的播放位置/时延推算主时钟并据此
     * 释放视频帧。把回报的播放位置前移 delay（或时延减去 delay），ijk 就提前 delay 释放视频帧，管线再延后 delay，
     * 画面与未改动的声音同步。真机先统计 ijk 实际调用哪个接口，再只平移该接口。
     */
    private fun installAudioClock(registrar: com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookRegistrar) {
        runCatching {
            registrar.exact("$ID.audio.timestamp", AudioTrack::class.java, "getTimestamp", AudioTimestamp::class.java) {
                after {
                    val track = instance as? AudioTrack ?: return@after
                    val rate = audioRates[track] ?: return@after
                    timestampCalls.incrementAndGet()
                    if (result == true) (argOrNull(0) as? AudioTimestamp)?.let {
                        if (it.framePosition > 0L && it.nanoTime > 0L) timestampSuccesses.incrementAndGet()
                    }
                    if (audioMode == AudioMode.TIMESTAMP && result == true)
                        (argOrNull(0) as? AudioTimestamp)?.let { it.framePosition += shiftFrames(rate) }
                }
            }
        }.onFailure { log("hook.missing", "audio.getTimestamp") }
        runCatching {
            registrar.exact("$ID.audio.head", AudioTrack::class.java, "getPlaybackHeadPosition") {
                after {
                    val track = instance as? AudioTrack ?: return@after
                    val rate = audioRates[track] ?: return@after
                    headCalls.incrementAndGet()
                    val head = result as? Int ?: return@after
                    if (audioMode == AudioMode.HEAD) result = head + shiftFrames(rate).toInt()
                }
            }
        }.onFailure { log("hook.missing", "audio.getPlaybackHeadPosition") }
        runCatching {
            registrar.exact("$ID.audio.latency", AudioTrack::class.java, "getLatency") {
                after {
                    val track = instance as? AudioTrack ?: return@after
                    if (audioRates[track] == null) return@after
                    latencyCalls.incrementAndGet()
                    val latency = result as? Int ?: return@after
                    result = FrameAudioClockCompensation.latencyMs(latency, audioDelayUs, audioMode)
                }
            }
        }.onFailure { log("hook.missing", "audio.getLatency") }
    }

    private fun shiftFrames(rate: Int): Long = audioDelayUs * rate / 1_000_000L

    private class DeferredCodec(val format: MediaFormat, val crypto: Any?, val configureFlags: Int,
                                val ticket: FrameDecoderGeneration.Ticket) {
        @Volatile var started = false
    }

    private fun localClientSurfacesActive(): Boolean =
        !playerProcess && localClientSurfaces.hasSingleActiveSurface()

    private fun backingSurfaceTexture(surface: Surface): SurfaceTexture? =
        surfaceTextures[surface]?.get()

    private fun isExternalRenderSurface(surface: Surface): Boolean =
        externalRenderSurfaces.containsKey(surface)

    private fun resolveSurfaceView(surface: Surface): SurfaceView? =
        if (hdrConfig.enabled) surfaceViews[surface]?.get() else null

    /** Hot-path cache-only HDR display check (zero Binder IPC on hook/render threads). */
    private fun cachedDisplaySupportsHdrForHotPath(): Boolean =
        VisualHdrCapabilities.cachedDisplaySupportsHdr(activeDisplayId) == true

    private fun isMainPlayerOptionOwner(owner: Any, isServiceItemClient: Boolean): Boolean =
        isMainPlayerOptionTarget(
            playerProcess = playerProcess,
            isServiceItemClient = isServiceItemClient,
            inMainOp = inMainOp.active,
            inMainDisplay = inMainDisplay.active,
            trackedMainPlayerOwner = mainPlayerOptionOwners.containsKey(owner)
        )

    private fun notifyBridgesForSurface(surface: Surface): Int {
        val matchedCodecs = synchronized(configured) {
            configured.entries.mapNotNull { (codec, decoder) ->
                if (decoder.display === surface) codec else null
            }
        }
        if (matchedCodecs.isEmpty()) return 0
        val matchedBridges = synchronized(bridges) {
            matchedCodecs.mapNotNull { bridges[it] }
        }
        for (bridge in matchedBridges) {
            bridge.onWindowGeometryChanged(surface)
        }
        return matchedBridges.size
    }

    /**
     * In cross-process `:ijkservice` playback, the decoder bridge cannot hold the main-process
     * `SurfaceView`. Reconcile API 35+ headroom directly on the main-process `SurfaceView` using
     * zero-IPC view/configuration metrics and the single-source [VisualHdrPolicy].
     */
    private fun reconcileMainProcessSurfaceViewHeadroom(surfaceView: SurfaceView, width: Int, height: Int) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        if (!hdrConfig.enabled || !cachedDisplaySupportsHdrForHotPath()) return
        val outW = if (width > 0) width else surfaceView.width
        val outH = if (height > 0) height else surfaceView.height
        if (outW <= 0 || outH <= 0) return
        val res = surfaceView.resources ?: return
        val dm = res.displayMetrics
        val isLandscape = res.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val isFullscreen = VisualHdrPolicy.isFullscreenExtent(
            outWidth = outW,
            outHeight = outH,
            displayWidth = dm.widthPixels,
            displayHeight = dm.heightPixels,
            isLandscapeDisplay = isLandscape
        )
        val desired = VisualHdrPolicy.desiredHeadroom(hdrConfig, isFullscreen)
        val previous = surfaceViewHeadrooms[surfaceView] ?: Float.NaN
        VisualHdrCapabilities.applySurfaceViewHeadroom(surfaceView, desired, previous) { applied ->
            surfaceViewHeadrooms[surfaceView] = applied
        }
    }

    /**
     * Auto HDR 宿主渲染层接入（跨代非混淆锚点，仅 `hdrConfig.enabled` 且屏幕支持 HDR 时注册）：
     * 1. 复用 [PlayerCodecForcePolicy] 在三类 ijk 选项入口关闭软硬解竞速（`Bundle` copy-on-change +
     *    `_setOption` 类型安全改写，校验 `category == 4`、主播放器归属与原生 HDR 跳过）；
     * 2. 挂钩 `PlayerConfiguration.getVideoRenderLayerType()`，仅对主播放器默认层（排除 Multi / 浮窗 /
     *    小窗 / 全景 / 外置渲染标志）返回 `IVideoRenderLayer$Type.TypeSurfaceView`；
     * 3. 挂钩 `SurfaceVideoRenderLayer` 追踪 `Surface -> SurfaceView`，定向通知匹配 `surface` 的 bridge，
     *    并在跨进程 `:ijkservice` 场景下直控 API 35+ `SurfaceView` headroom 与销毁复位。
     */
    private fun installHdrRenderLayerHooks(
        environment: HookEnvironment,
        registrar: com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookRegistrar,
        hook: (String, () -> Unit) -> Unit
    ): Boolean {
        var optionHooksInstalled = 0
        val hookedSignatures = HashSet<String>()
        val intType = Int::class.javaPrimitiveType!!
        val longType = Long::class.javaPrimitiveType!!

        for (className in HDR_IJK_OPTION_CLASSES) {
            val isServiceItemClient = className != PLAYER
            val ownerClass = environment.hookPoints.resolveClass("$ID.hdr.option_owner.${className.substringAfterLast('.')}", className)
                ?: continue
            val ownerTag = if (className == HDR_IJK_OPTION_CLASSES.first()) "" else ".${ownerClass.simpleName}"

            val bundleMethod = KavaMemberLookup.methods(ownerClass, includeSuperclasses = true, makeAccessible = true) {
                it.name == "setOptionBundle" &&
                    !it.isStatic &&
                    it.parameterTypes.contentEquals(arrayOf(intType, android.os.Bundle::class.java))
            }.singleOrNull()
            if (bundleMethod != null && hookedSignatures.add("${bundleMethod.declaringClass.name}#${bundleMethod.toGenericString()}")) {
                hook("hdr.item_options$ownerTag") {
                    registrar.exact(
                        "$ID.hdr.item_options$ownerTag",
                        bundleMethod.declaringClass,
                        bundleMethod.name,
                        *bundleMethod.parameterTypes
                    ) {
                        before {
                            HostThreadGuard.run("frame_interp.hdr.item_options") {
                                if ((argOrNull(0) as? Number)?.toInt() != PlayerCodecForcePolicy.IJK_OPT_CATEGORY_PLAYER) return@run
                                val owner = instance ?: return@run
                                if (!isMainPlayerOptionOwner(owner, isServiceItemClient)) return@run
                                val bundle = argOrNull(1) as? android.os.Bundle ?: return@run
                                if (bundleHasNonZeroHdrType(bundle)) {
                                    nativeHdrOptionOwners[owner] = true
                                    return@run
                                }
                                if (!cachedDisplaySupportsHdrForHotPath()) return@run
                                val rewrite = PlayerCodecForcePolicy.rewriteDecoderRaceOffBundle(bundle) ?: return@run
                                args[1] = rewrite.bundle
                                log("hdr.decoder_race.disabled", "direct_surface key=${rewrite.matchedKey}")
                            }
                        }
                    }
                    optionHooksInstalled++
                }
            }

            val optionMethods = KavaMemberLookup.declaredMethods(ownerClass, makeAccessible = true) {
                it.name == "_setOption" &&
                    !it.isStatic &&
                    it.parameterCount == 3 &&
                    it.parameterTypes[0] == intType &&
                    it.parameterTypes[1] == String::class.java &&
                    (it.parameterTypes[2] == longType || it.parameterTypes[2] == String::class.java)
            }.distinctBy(Method::toGenericString)
            optionMethods.forEachIndexed { index, method ->
                if (!hookedSignatures.add("${method.declaringClass.name}#${method.toGenericString()}")) return@forEachIndexed
                hook("hdr.option$ownerTag.$index") {
                    registrar.exact(
                        "$ID.hdr.option$ownerTag.$index",
                        method.declaringClass,
                        method.name,
                        *method.parameterTypes
                    ) {
                        before {
                            HostThreadGuard.run("frame_interp.hdr.option") {
                                if ((argOrNull(0) as? Number)?.toInt() != PlayerCodecForcePolicy.IJK_OPT_CATEGORY_PLAYER) return@run
                                val owner = instance ?: return@run
                                if (!isMainPlayerOptionOwner(owner, isServiceItemClient)) return@run
                                val key = argOrNull(1) as? String ?: return@run
                                val current = argOrNull(2)
                                if (key == PlayerCodecForcePolicy.OPT_HDR_VIDEO_TYPE) {
                                    if (PlayerCodecForcePolicy.isNonZeroOptionValue(current)) {
                                        nativeHdrOptionOwners[owner] = true
                                    } else {
                                        nativeHdrOptionOwners.remove(owner)
                                    }
                                    return@run
                                }
                                if (nativeHdrOptionOwners.containsKey(owner)) return@run
                                if (!cachedDisplaySupportsHdrForHotPath()) return@run
                                val rewritten = PlayerCodecForcePolicy.rewriteDecoderRaceOptionArg(key, current) ?: return@run
                                args[2] = rewritten
                                log("hdr.decoder_race.disabled", "option key=$key")
                            }
                        }
                    }
                    optionHooksInstalled++
                }
            }
        }

        if (playerProcess) return optionHooksInstalled > 0

        // 轻量 Activity.onResume 同步：不触碰窗口属性/120Hz/AudioTrack，仅在主进程提前更新 activeDisplayId
        // 并在缓存未命中时经后台执行器异步预热 HDR 显示能力，消除冷启动首播空窗与纯 HDR 折叠屏副屏失配。
        runCatching {
            hook("hdr.display.resume") {
                registrar.exact("$ID.hdr.display.resume", Activity::class.java, "onResume") {
                    after {
                        HostThreadGuard.run("frame_interp.hdr.display_resume") {
                            val activity = instance as? Activity ?: return@run
                            if (activity.isDestroyed || activity.isFinishing) return@run
                            val displayId = currentDisplay(activity)?.displayId ?: android.view.Display.DEFAULT_DISPLAY
                            activeDisplayId = displayId
                            if (VisualHdrCapabilities.cachedDisplaySupportsHdr(displayId) == null) {
                                val appContext = activity.applicationContext ?: return@run
                                runCatching {
                                    activationExecutor.execute(HostThreadGuard.runnable("frame_interp.hdr.resume_prewarm") {
                                        VisualHdrCapabilities.prewarmDisplaySupport(appContext, displayId)
                                    })
                                }
                            }
                        }
                    }
                }
            }
        }.onFailure { log("hdr.hook.missing", "display_resume:${it.javaClass.simpleName}") }

        var renderLayerHooked = false
        runCatching {
            val cfgClass = environment.hookPoints.resolveClass("$ID.hdr.player_config", PLAYER_CONFIGURATION)
                ?: return@runCatching
            val typeEnumClass = environment.hookPoints.resolveClass("$ID.hdr.render_layer_type_enum", VIDEO_RENDER_LAYER_TYPE)
                ?: return@runCatching
            val surfaceViewType = typeEnumClass.enumConstants?.firstOrNull {
                (it as? Enum<*>)?.name == "TypeSurfaceView"
            } ?: return@runCatching
            val getRenderLayerMethod = environment.hookPoints.resolveExact(
                "$ID.hdr.render_layer_type",
                cfgClass,
                "getVideoRenderLayerType"
            ) ?: return@runCatching
            val playerTypeMethod = KavaMemberLookup.methodOrNull(cfgClass, "getPlayerType")?.takeIf { it.makeAccessible() }
            val disallowedFlagGetters = KavaMemberLookup.declaredMethods(cfgClass, makeAccessible = true) { m ->
                !m.isStatic &&
                    m.parameterCount == 0 &&
                    (m.returnType == Boolean::class.javaPrimitiveType || m.returnType == Boolean::class.javaObjectType) &&
                    isDisallowedRenderLayerFlagGetterName(m.name)
            }
            hook("hdr.render_layer_type") {
                registrar.exact("$ID.hdr.render_layer_type", getRenderLayerMethod.declaringClass, getRenderLayerMethod.name) {
                    after {
                        HostThreadGuard.run("frame_interp.hdr.render_layer_type") {
                            if (hasThrowable || result != null) return@run
                            val cfg = instance ?: return@run
                            if (!cachedDisplaySupportsHdrForHotPath()) return@run
                            val playerTypeName = playerTypeMethod?.let {
                                runCatching { (it.invoke(cfg) as? Enum<*>)?.name }.getOrNull()
                            }
                            val disallowedFlagActive = disallowedFlagGetters.any { getter ->
                                runCatching { getter.invoke(cfg) as? Boolean }.getOrNull() == true
                            }
                            if (!shouldForceSurfaceViewRenderLayer(playerTypeName, disallowedFlagActive)) return@run
                            result = surfaceViewType
                            log("hdr.render_layer.bypass", "TypeSurfaceView type=${playerTypeName ?: "default"}")
                        }
                    }
                }
                renderLayerHooked = true
            }
        }.onFailure { log("hdr.hook.missing", "render_layer_type:${it.javaClass.simpleName}") }

        var surfaceLayerHooks = 0
        runCatching {
            val layerClass = environment.hookPoints.resolveClass("$ID.hdr.surface_layer", SURFACE_VIDEO_RENDER_LAYER)
                ?: return@runCatching
            environment.hookPoints.resolveExact("$ID.hdr.sv_created", layerClass, "surfaceCreated", SurfaceHolder::class.java)
                ?.let { m ->
                    hook("hdr.sv_created") {
                        registrar.exact("$ID.hdr.sv_created", m.declaringClass, m.name, *m.parameterTypes) {
                            before {
                                HostThreadGuard.run("frame_interp.hdr.sv_created") {
                                    val sv = instance as? SurfaceView ?: return@run
                                    val surface = (argOrNull(0) as? SurfaceHolder)?.surface ?: return@run
                                    surfaceViews[surface] = WeakReference(sv)
                                }
                            }
                        }
                        surfaceLayerHooks++
                    }
                }
            environment.hookPoints.resolveExact(
                "$ID.hdr.sv_changed",
                layerClass,
                "surfaceChanged",
                SurfaceHolder::class.java,
                intType,
                intType,
                intType
            )?.let { m ->
                hook("hdr.sv_changed") {
                    registrar.exact("$ID.hdr.sv_changed", m.declaringClass, m.name, *m.parameterTypes) {
                        before {
                            HostThreadGuard.run("frame_interp.hdr.sv_changed.before") {
                                val sv = instance as? SurfaceView ?: return@run
                                val surface = (argOrNull(0) as? SurfaceHolder)?.surface ?: return@run
                                surfaceViews[surface] = WeakReference(sv)
                            }
                        }
                        after {
                            HostThreadGuard.run("frame_interp.hdr.sv_changed.after") {
                                val sv = instance as? SurfaceView
                                val surface = (argOrNull(0) as? SurfaceHolder)?.surface ?: return@run
                                val notified = notifyBridgesForSurface(surface)
                                if (notified == 0 && sv != null) {
                                    val w = (argOrNull(2) as? Int) ?: 0
                                    val h = (argOrNull(3) as? Int) ?: 0
                                    reconcileMainProcessSurfaceViewHeadroom(sv, w, h)
                                }
                            }
                        }
                    }
                    surfaceLayerHooks++
                }
            }
            environment.hookPoints.resolveExact("$ID.hdr.sv_destroyed", layerClass, "surfaceDestroyed", SurfaceHolder::class.java)
                ?.let { m ->
                    hook("hdr.sv_destroyed") {
                        registrar.exact("$ID.hdr.sv_destroyed", m.declaringClass, m.name, *m.parameterTypes) {
                            before {
                                HostThreadGuard.run("frame_interp.hdr.sv_destroyed") {
                                    val surface = (argOrNull(0) as? SurfaceHolder)?.surface
                                    if (surface != null) {
                                        surfaceViews.remove(surface)
                                    }
                                    val sv = instance as? SurfaceView ?: return@run
                                    val previousHeadroom = surfaceViewHeadrooms.remove(sv)
                                    if (previousHeadroom != null && previousHeadroom.isFinite() && previousHeadroom > 1.01f) {
                                        VisualHdrCapabilities.applySurfaceViewHeadroom(sv, 1.0f, previousHeadroom)
                                    }
                                }
                            }
                        }
                        surfaceLayerHooks++
                    }
                }
        }.onFailure { log("hdr.hook.missing", "surface_layer:${it.javaClass.simpleName}") }

        return optionHooksInstalled > 0 && renderLayerHooked && surfaceLayerHooks == 3
    }

    @Suppress("DEPRECATION")
    private fun bundleHasNonZeroHdrType(bundle: android.os.Bundle): Boolean =
        bundle.containsKey(PlayerCodecForcePolicy.OPT_HDR_VIDEO_TYPE) &&
            PlayerCodecForcePolicy.isNonZeroOptionValue(bundle.get(PlayerCodecForcePolicy.OPT_HDR_VIDEO_TYPE))

    private fun physicalDisplayBounds(): Pair<Int, Int>? = runCatching {
        val app = ReflectAccess.currentApplication()
        val mode = app?.getSystemService(android.hardware.display.DisplayManager::class.java)
            ?.getDisplay(activeDisplayId)?.mode
        if (mode != null && mode.physicalWidth > 0 && mode.physicalHeight > 0) {
            return@runCatching mode.physicalWidth to mode.physicalHeight
        }
        val dm = android.content.res.Resources.getSystem().displayMetrics
        if (dm.widthPixels > 0 && dm.heightPixels > 0) dm.widthPixels to dm.heightPixels else null
    }.getOrNull()

    private fun isOwnedDisplay(surface: Surface): Boolean =
        surface.isValid && (playerProcess || mainSurfaces.contains(surface) || localClientSurfaces.contains(surface) || localClientSurfacesActive() || externalRenderSurfaces.containsKey(surface))

    private class PendingDecoder(val format: MediaFormat, val display: Surface, val crypto: Any?,
                                 val ticket: FrameDecoderGeneration.Ticket,
                                 val attempt: FramePlaybackRoutes.Attempt = FramePlaybackRoutes.Attempt(),
                                 val configureFlags: Int = 0) {
        @Volatile var started = false
        @Volatile var waitingForRife = false
        // Access under decoderGeneration's lock, including module-owned setOutputSurface calls.
        var externalChanges = 0
        var overlappingChanges = false
        var changedDisplay: Surface? = null
        var repeatedDisplay = false
    }
    private val pending = FramePendingTakeovers<MediaCodec, PendingDecoder>()

    private fun canAttempt(decoder: PendingDecoder): Boolean =
        routes?.let { !decoder.waitingForRife || it.rifeCanAdvance(decoder.attempt) } == true

    private fun awaitEngine(codec: MediaCodec, decoder: PendingDecoder) {
        decoderGeneration.commit(codec, decoder.ticket) {
            pending.await(codec, decoder, { canAttempt(decoder) }, ::schedulePendingTakeover)
        }
    }

    private fun schedulePendingTakeover() {
        if (!pendingDrainScheduled.compareAndSet(false, true)) return
        runCatching { activationExecutor.execute(HostThreadGuard.runnable("frame.late") {
            try { attachPending() }
            finally {
                pendingDrainScheduled.set(false)
                if (pending.hasReady(::canAttempt)) schedulePendingTakeover()
            }
        }) }.onFailure { pendingDrainScheduled.set(false); log("bridge.late.skip", "queue") }
    }

    private fun detachDecoder(codec: MediaCodec, ticket: FrameDecoderGeneration.Ticket? = null): FramePlaybackBridge? {
        var detached: FramePlaybackBridge? = null
        decoderGeneration.end(codec, ticket) {
            pending.remove(codec); configured.remove(codec); deferredSurface.remove(codec); detached = bridges.remove(codec)
            if (detached != null) audioDelayUs = 0L
        }
        return detached
    }

    private fun maybeScheduleUnverifiedReprobe() {
        val current = providerRoutes ?: return
        if (current.probeVerified) return
        val provider = current.provider
        if (provider == null) {
            if (!FrameInterpolationProviderBridge.isBootstrapUnavailable()) return
            val nowNs = System.nanoTime()
            val allowed = synchronized(unverifiedReprobeLock) {
                if (unverifiedReprobeProvider != null) {
                    unverifiedReprobeProvider = null
                    unverifiedReprobeAttempts = 0
                    lastUnverifiedReprobeNs = 0L
                }
                if (!shouldAllowUnverifiedReprobe(unverifiedReprobeAttempts, lastUnverifiedReprobeNs, nowNs)) {
                    false
                } else {
                    unverifiedReprobeAttempts++
                    lastUnverifiedReprobeNs = nowNs
                    true
                }
            }
            if (allowed) {
                FrameInterpolationProviderBridge.requestDeferredReprobe()
            }
            return
        }
        if (provider !== FrameInterpolationProviderBridge.activeProvider()) return
        val action = unverifiedReprobeAction ?: return
        val nowNs = System.nanoTime()
        val allowed = synchronized(unverifiedReprobeLock) {
            if (unverifiedReprobeProvider !== provider) {
                unverifiedReprobeProvider = provider
                unverifiedReprobeAttempts = 0
                lastUnverifiedReprobeNs = 0L
            }
            if (!shouldAllowUnverifiedReprobe(unverifiedReprobeAttempts, lastUnverifiedReprobeNs, nowNs)) {
                false
            } else {
                unverifiedReprobeAttempts++
                lastUnverifiedReprobeNs = nowNs
                true
            }
        }
        if (allowed) {
            action(provider)
        }
    }

    /** 引擎就绪后接管冷启动期间已原生播放的解码器：在 worker 上把其输出切到捕获 Surface。 */
    private fun attachPending() {
        maybeScheduleUnverifiedReprobe()
        val routes = routes ?: return
        val waiting = pending.takeReady(::canAttempt)
        for ((codec, decoder) in waiting) {
            if (!decoderGeneration.matches(codec, decoder.ticket)) continue
            val weakCodec = WeakReference(codec)
            val ticket = decoder.ticket
            val host = object : FrameCaptureBridge.Host by bridgeHost {
                override fun onDisplayLimited(codec: MediaCodec, hz: Float) {
                    if (!ticket.isActive() || playerProcess) return
                    decoder.attempt.limitDisplayHz(hz)
                    displayLimit = minOf(displayLimit ?: hz, hz)
                    reattach(codec, ticket, "limit=${hz.toInt()}Hz")
                }
                override fun onRebuild(codec: MediaCodec) = reattach(codec, ticket, "overload")
                override fun onSourceFpsObserved(codec: MediaCodec, sourceFps: Float) {
                    if (!ticket.isActive()) return
                    if (decoder.attempt.observedSourceFps != null) return
                    decoder.attempt.observedSourceFps = sourceFps
                    reattach(codec, ticket, "fps=${sourceFps.toInt()}")
                }
                override fun displayLimitHz(): Float? = decoder.attempt.displayLimitHz ?: displayLimit
                override fun setAudioDelayUs(delayUs: Long) {
                    if (ticket.isActive()) bridgeHost.setAudioDelayUs(delayUs)
                }
                override fun onStatus(status: FrameStatus) {
                    if (ticket.isActive()) bridgeHost.onStatus(status)
                }
            }
            val outcome = try {
                routes.attach(codec, decoder.format, decoder.display, decoder.crypto, host, decoder.attempt,
                    requestedTargetFps = verificationTarget(), isCurrent = ticket::isActive,
                    attach = { surface -> weakCodec.get()?.let { changeOutput(it, ticket, surface) } == true },
                    configureFlags = decoder.configureFlags,
                    onWindowFailed = { backend -> weakCodec.get()?.let { reattach(it, ticket, "$backend-failed") } })
            } catch (failure: Exception) {
                log("route.error", failure.javaClass.simpleName)
                continue
            } catch (failure: LinkageError) {
                log("route.error", failure.javaClass.simpleName)
                continue
            }
            when (outcome) {
                is FramePlaybackRoutes.Result.Attached -> {
                    val published = decoderGeneration.commit(codec, ticket) {
                        bridges[codec] = outcome.bridge
                        outcome.bridge.onPublished()
                    }
                    if (!published) outcome.bridge.close()
                }
                FramePlaybackRoutes.Result.WaitForRife -> {
                    decoder.waitingForRife = true
                    awaitEngine(codec, decoder)
                }
                FramePlaybackRoutes.Result.WaitForMedia -> {
                    // MediaCodec output metadata and AudioTrack attributes can arrive after start.
                    mediaRetryHandler.postDelayed(HostThreadGuard.runnable("frame_interp.media_retry") {
                        val current = weakCodec.get() ?: return@runnable
                        val next = configured[current] ?: return@runnable
                        if (next.ticket === ticket) awaitEngine(current, next)
                    }, decoder.attempt.mediaRetryDelayMs)
                }
                FramePlaybackRoutes.Result.Original -> Unit
            }
        }
    }

    private fun finishHostOutputChange(codec: MediaCodec, previous: PendingDecoder, changed: Surface?) {
        var old: FramePlaybackBridge? = null
        decoderGeneration.commit(codec, previous.ticket) {
            if (changed != null) previous.changedDisplay = changed
            if (--previous.externalChanges != 0) return@commit
            val surface = previous.changedDisplay
            val overlapping = previous.overlappingChanges
            val mixed = overlapping && previous.repeatedDisplay
            previous.changedDisplay = null
            previous.overlappingChanges = false
            previous.repeatedDisplay = false
            if (surface == null) return@commit
            // A real retarget racing a redirected repeat may leave either buffer queue on the codec.
            // Establish the successful host destination before releasing the old QCOM input.
            if (mixed && !changeOutput(codec, previous.ticket, surface)) return@commit
            decoderGeneration.replace(codec, previous.ticket) { ticket ->
                pending.remove(codec)
                old = bridges.remove(codec)
                configured.remove(codec)
                if (!overlapping && isOwnedDisplay(surface)) {
                    val decoder = PendingDecoder(previous.format, surface, previous.crypto, ticket,
                        configureFlags = previous.configureFlags)
                    decoder.started = previous.started
                    configured[codec] = decoder
                    if (decoder.started) awaitEngine(codec, decoder)
                }
            }
        }
        if (old != null) { audioDelayUs = 0; old?.close() }
    }

    private fun finishDeferredSurfaceBind(codec: MediaCodec, deferred: DeferredCodec, surface: Surface, apk: File) {
        if (nativeOnly) return
        if (!isOwnedDisplay(surface)) {
            log("output.surface.skip.owner", "unowned_surface")
            return
        }
        if (!activate(apk)) return
        decoderGeneration.commit(codec, deferred.ticket) {
            if (deferredSurface[codec] !== deferred) return@commit
            deferredSurface.remove(codec)
            resetDisplayLimit("output.surface")
            val decoder = PendingDecoder(deferred.format, surface, deferred.crypto, deferred.ticket,
                configureFlags = deferred.configureFlags)
            decoder.started = deferred.started
            configured[codec] = decoder
            log("output.surface.owned", "deferred_video_decoder")
            if (decoder.started) awaitEngine(codec, decoder)
        }
    }

    private fun changeOutput(codec: MediaCodec, ticket: FrameDecoderGeneration.Ticket, surface: Surface): Boolean {
        var changed = false
        decoderGeneration.commit(codec, ticket) {
            if (configured[codec]?.externalChanges != 0) return@commit
            changingOutput.enter()
            try { changed = runCatching { codec.setOutputSurface(surface) }.isSuccess }
            finally { changingOutput.leave() }
        }
        return changed
    }

    /** Called after the backend has disconnected its EGL producer and restored native playback. */
    private fun reattach(codec: MediaCodec, ticket: FrameDecoderGeneration.Ticket, reason: String) {
        val previous = configured[codec]?.takeIf { it.ticket === ticket } ?: return
        decoderGeneration.replace(codec, ticket) { next ->
            val replacement = PendingDecoder(previous.format, previous.display, previous.crypto, next,
                previous.attempt, previous.configureFlags)
            replacement.started = true
            configured[codec] = replacement
            bridges.remove(codec)
            awaitEngine(codec, replacement)
        } ?: return
        log("bridge.retarget", reason)
    }

    /** 首次需要补偿时按 ijk 已调用过的接口选择平移方式；都没有调用过才退回写静音。 */
    private fun chooseAudioMode() {
        if (audioModeRef.get() != AudioMode.UNDECIDED) return
        val chosen = FrameAudioClockCompensation.choose(timestampSuccesses.get(), headCalls.get(), latencyCalls.get())
        if (audioModeRef.compareAndSet(AudioMode.UNDECIDED, chosen)) {
            log("audio.mode", "$chosen timestamp=${timestampCalls.get()} valid=${timestampSuccesses.get()} " +
                "head=${headCalls.get()} latency=${latencyCalls.get()}")
        }
    }

    private val audioModeRef = java.util.concurrent.atomic.AtomicReference(AudioMode.UNDECIDED)
    private val audioMode: AudioMode get() = audioModeRef.get()
    private val audioRates = Collections.synchronizedMap(WeakHashMap<AudioTrack, Int>())
    private val timestampCalls = java.util.concurrent.atomic.AtomicInteger()
    private val timestampSuccesses = java.util.concurrent.atomic.AtomicInteger()
    private val headCalls = java.util.concurrent.atomic.AtomicInteger()
    private val latencyCalls = java.util.concurrent.atomic.AtomicInteger()

    private fun triggerActivate(apk: File) {
        if (!activate(apk)) Unit
    }

    /** 首次见到主显示 Surface 时决定本进程是否启用，并在后台预热引擎。 */
    private fun activate(apk: File): Boolean {
        active?.let { return it }
        if (!anyVisualEnabled && !verificationAllowed) return false
        if (!activationScheduled.compareAndSet(false, true)) return true
        val post = environment.postToMain
        if (post == null) {
            activationScheduled.set(false)
            log("activate.wait", "dispatcher")
            return true
        }
        post {
            runCatching { activationExecutor.execute(HostThreadGuard.runnable("frame_interp.activate") {
                try { prepareActivation(apk) }
                catch (failure: Exception) { log("activate.failed", failure.javaClass.simpleName) }
                finally { activationScheduled.set(false) }
            }) }.onFailure { activationScheduled.set(false); log("activate.wait", "queue") }
        }
        return true
    }

    /** Host directories, debug opt-in files and display metadata are resolved off the Hook thread. */
    private fun prepareActivation(apk: File) {
        synchronized(this) {
            if (active != null) return
            val host = ReflectAccess.currentApplication() ?: run { log("activate.wait", "application"); return }
            val external = if (verificationAllowed) host.getExternalFilesDir(null) else null
            val verifying = verificationAllowed && external != null && File(external, "$VERIFY_DIR/enable").isFile
            val interpolationActive = enabled || verifying
            val hdrActive = hdrConfig.enabled && VisualHdrCapabilities.prewarmDisplaySupport(host, activeDisplayId)
            val decided = interpolationActive || srConfig.enabled || hdrActive
            if (interpolationActive) ensureDisplayModeListener(host)
            if (hdrActive) ensureHdrDisplayListener(host)
            nativeOnly = verificationAllowed && external != null && File(external, "$VERIFY_DIR/native-only").isFile
            gpuDiagnostics = verificationAllowed && external != null && File(external, "$VERIFY_DIR/measure-gpu").isFile
            if (decided && !nativeOnly) {
                if (!interpolationActive) {
                    // 纯超分/自动 HDR 模式：无需等待插帧插件或加载 RIFE 权重，直接发布纯 GLES 路由。
                    val srOnlyRoutes = FramePlaybackRoutes(
                        rife = null,
                        strategy = FramePlaybackRoutes.Strategy.Unavailable,
                        interpolationEnabled = false,
                        srConfig = srConfig,
                        hdrConfig = if (hdrActive) hdrConfig else VisualHdrConfig.DISABLED,
                        resolveSurfaceTexture = ::backingSurfaceTexture,
                        isExternalRenderSurface = ::isExternalRenderSurface,
                        resolveSurfaceView = ::resolveSurfaceView,
                        displayBoundsProvider = ::physicalDisplayBounds,
                        displaySupportsHdrProvider = ::cachedDisplaySupportsHdrForHotPath,
                        activeDisplayIdProvider = { activeDisplayId }
                    )
                    providerRoutes = ProviderRoutes(FrameInterpolationProviderBridge.activeProvider(), srOnlyRoutes)
                    log("sr.routes.ready", "sr=${srConfig.enabled}(${srConfig.mode.wireValue}) hdr=$hdrActive(${hdrConfig.scope.wireValue}/${hdrConfig.strength.wireValue})")
                    schedulePendingTakeover()
                } else {
                val debugModel = external?.let { File(it, "$VERIFY_DIR/${FrameModelSpec.NAME}") }
                // RIFE 权重随 `.bilp v2` 插件按需物化；仅 debug 验证构建允许通过 Verify 目录覆盖模型文件。
                val modelSource: () -> File? = {
                    if (verifying && debugModel != null && File(debugModel, FrameModelSpec.WEIGHTS.fileName).isFile) debugModel
                    else null
                }
                // 能力测量到面板分辨率为止：面板达 4K 才测 3840×2160（4K 测量本身约占 500 MB 显存池）。
                val panelLong = runCatching {
                    host.getSystemService(android.hardware.display.DisplayManager::class.java)
                        ?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.supportedModes
                        ?.maxOfOrNull { maxOf(it.physicalWidth, it.physicalHeight) }
                }.getOrNull() ?: 0
                val sizes = listOf(1280 to 720, 1920 to 1080, 2560 to 1440) +
                    (if (panelLong >= 3840) listOf(3840 to 2160) else emptyList())
                val modePolicy = FrameInterpolationModePolicy(forceMode, forcedMode)
                val dumpDir = if (verifying) File(external, "$VERIFY_DIR/dump").apply { mkdirs() } else null

                fun publishRoutes(provider: FrameRifePluginProvider?, logEvent: String) {
                    val previous = providerRoutes
                    if (shouldDeferRoutePublish(provider, verifying, FrameInterpolationProviderBridge.isBootstrapSettled())) {
                        log(logEvent, "waiting_plugin_bootstrap")
                        return
                    }
                    if ((previous != null && previous.provider === provider && previous.probeVerified) ||
                        provider !== FrameInterpolationProviderBridge.activeProvider()
                    ) return
                    var capabilities: FrameGpuCapabilities? = null
                    var probeVerified = provider == null && !FrameInterpolationProviderBridge.isBootstrapUnavailable()
                    var probeOutcomeTag = when {
                        provider == null && FrameInterpolationProviderBridge.isBootstrapUnavailable() -> "bootstrap_unavailable"
                        provider == null -> "no_provider"
                        else -> "unknown"
                    }
                    if (provider != null) {
                        when (val probeResult = FrameGpuCapabilityProbe.probeDetailed(provider)) {
                            is FrameGpuProbeResult.Ready -> {
                                capabilities = probeResult.capabilities
                                probeVerified = !probeResult.capabilities.transientQcomLibraryMiss
                                probeOutcomeTag = if (probeVerified) "ready" else "qcom_library_transient"
                            }
                            is FrameGpuProbeResult.HardwareUnsupported -> {
                                capabilities = probeResult.capabilities
                                probeVerified = true
                                probeOutcomeTag = "hardware_unsupported"
                            }
                            is FrameGpuProbeResult.RestartRequired -> {
                                probeVerified = true
                                probeOutcomeTag = "restart_required:${probeResult.detail ?: "unknown"}"
                            }
                            is FrameGpuProbeResult.PluginUnavailable -> {
                                probeVerified = false
                                probeOutcomeTag = "plugin_unavailable:${probeResult.detail ?: "unknown"}"
                            }
                            is FrameGpuProbeResult.TransientFailure -> {
                                probeVerified = false
                                probeOutcomeTag = "transient:${probeResult.reason}"
                            }
                        }
                    }
                    if (provider !== FrameInterpolationProviderBridge.activeProvider()) return
                    if (previous != null && previous.provider === provider && capabilities == null) {
                        if (probeVerified && !previous.probeVerified) {
                            providerRoutes = previous.copy(probeVerified = true)
                        }
                        log(logEvent, "probe=$probeOutcomeTag keep_previous=true")
                        return
                    }
                    if (!probeVerified && provider != null) {
                        synchronized(unverifiedReprobeLock) {
                            if (unverifiedReprobeProvider !== provider) {
                                unverifiedReprobeProvider = provider
                                unverifiedReprobeAttempts = 0
                                lastUnverifiedReprobeNs = System.nanoTime()
                            } else if (lastUnverifiedReprobeNs == 0L) {
                                lastUnverifiedReprobeNs = System.nanoTime()
                            }
                        }
                    } else {
                        synchronized(unverifiedReprobeLock) {
                            if (unverifiedReprobeProvider === provider) {
                                unverifiedReprobeProvider = null
                                unverifiedReprobeAttempts = 0
                                lastUnverifiedReprobeNs = 0L
                            }
                        }
                    }
                    val routeStrategy = if (provider == null && !verifying) {
                        FramePlaybackRoutes.Strategy.Unavailable
                    } else {
                        resolveRouteStrategy(modePolicy, capabilities)
                    }
                    if (previous != null &&
                        previous.provider === provider &&
                        previous.value.strategy == routeStrategy
                    ) {
                        if (probeVerified != previous.probeVerified) {
                            providerRoutes = previous.copy(probeVerified = probeVerified)
                        }
                        log(logEvent, "force=$forceMode configured=$forcedMode strategy=${routeStrategy.logName} probe=$probeOutcomeTag keep_previous=true")
                        return
                    }
                    val holder = FrameInterpolationEngineHolder(apk, host.codeCacheDir, modelSource,
                        log = { event, detail -> log(event, detail) }, capabilitySizes = sizes,
                        dumpDir = dumpDir, bypassFrameBudget = modePolicy.bypassFrameBudget)
                    holder.onReady = ::schedulePendingTakeover
                    holder.onPreparationChanged = ::schedulePendingTakeover
                    val routes = FramePlaybackRoutes(
                        rife = holder,
                        strategy = routeStrategy,
                        interpolationEnabled = true,
                        srConfig = srConfig,
                        hdrConfig = if (hdrActive) hdrConfig else VisualHdrConfig.DISABLED,
                        resolveSurfaceTexture = ::backingSurfaceTexture,
                        isExternalRenderSurface = ::isExternalRenderSurface,
                        resolveSurfaceView = ::resolveSurfaceView,
                        displayBoundsProvider = ::physicalDisplayBounds,
                        displaySupportsHdrProvider = ::cachedDisplaySupportsHdrForHotPath,
                        activeDisplayIdProvider = { activeDisplayId }
                    )
                    providerRoutes = ProviderRoutes(provider, routes, probeVerified = probeVerified)
                    previous?.value?.rife?.retire()
                    log(logEvent, "force=$forceMode configured=$forcedMode strategy=${routeStrategy.logName} probe=$probeOutcomeTag sr=${srConfig.enabled} hdr=$hdrActive")
                    schedulePendingTakeover()
                }

                fun scheduleProviderRefresh(provider: FrameRifePluginProvider?, logEvent: String = "plugin.updated") {
                    if (provider !== FrameInterpolationProviderBridge.activeProvider()) return
                    providerRefresh.submit(provider, demanded = true) {
                        HostThreadGuard.run("frame_interp.plugin_refresh") { publishRoutes(provider, logEvent) }
                    }
                }

                unverifiedReprobeAction = { target -> scheduleProviderRefresh(target, "probe.retry") }
                publishRoutes(FrameInterpolationProviderBridge.activeProvider(), "mode.policy")
                if (pluginListenerRegistered.compareAndSet(false, true)) {
                    FrameInterpolationProviderBridge.addListener { updated -> scheduleProviderRefresh(updated) }
                }
                // Provider publication can race initial probing before the listener is attached.
                if (routes == null) scheduleProviderRefresh(FrameInterpolationProviderBridge.activeProvider())
                }
            }
            log("activate", "enabled=$enabled sr=${srConfig.enabled} hdr=$hdrActive verifying=$verifying decided=$decided")
            active = decided
        }
    }

    private object AutoRifeStrategy : FramePlaybackRoutes.Strategy {
        override val allowsQcom = false
        override val allowsRife = true
        override val bypassFrameBudget = false
        override val logName = "auto:rife"
    }

    internal fun resolveRouteStrategy(
        modePolicy: FrameInterpolationModePolicy,
        capabilities: FrameGpuCapabilities?
    ): FramePlaybackRoutes.Strategy = if (modePolicy.forceMode) {
        val resolved = capabilities?.let(modePolicy::resolveForcedMode)
            ?: when {
                capabilities != null -> null
                modePolicy.configuredMode.isBlank() -> FrameInterpolationMode.RIFE
                FrameInterpolationMode.fromWireValue(modePolicy.configuredMode) == FrameInterpolationMode.RIFE ->
                    FrameInterpolationMode.RIFE
                else -> null
            }
        when (resolved) {
            null -> FramePlaybackRoutes.Strategy.Unavailable
            else -> FramePlaybackRoutes.Strategy.Forced(resolved)
        }
    } else when {
        capabilities?.qcomMotionSupported == true -> FramePlaybackRoutes.Strategy.Auto
        capabilities == null || capabilities.rifeVulkanSupported -> AutoRifeStrategy
        else -> FramePlaybackRoutes.Strategy.Unavailable
    }

    private val bridgeHost = object : FrameCaptureBridge.Host {
        private var faultCheckedNs = 0L
        private var rejectClock = false
        @Synchronized override fun rejectClockForVerification(): Boolean {
            if (!verificationAllowed) return false
            val now = System.nanoTime()
            if (now - faultCheckedNs >= 250_000_000L) {
                faultCheckedNs = now
                rejectClock = ReflectAccess.currentApplication()?.getExternalFilesDir(null)?.let {
                    File(it, "$VERIFY_DIR/enable").isFile && File(it, "$VERIFY_DIR/reject-clock").isFile
                } == true
            }
            return rejectClock
        }
        override fun setAudioDelayUs(delayUs: Long) {
            if (delayUs > 0L) chooseAudioMode()
            // 覆盖时间线允许的最大延迟 250 ms + 相位锁定（≤ 100 ms）；正式播放当前用 150 ms。
            audioDelayUs = delayUs.coerceIn(0L, 350_000L)
        }
        override fun playbackRateReader(surface: Surface): () -> Double =
            if (!playerProcess) {
                val localReader = if (localClientSurfaces.hasActiveSurface()) {
                    localClientSurfaces.rateReader(surface, allowServiceAlias = !mainSurfaces.contains(surface))
                } else {
                    null
                }
                val mainReader = if (mainSurfaces.contains(surface) || externalRenderSurfaces.containsKey(surface)) {
                    mainSurfaces.rateReader(surface, externalRenderSurfaces.containsKey(surface))
                } else {
                    null
                }
                when {
                    localReader != null && mainReader != null -> {
                        {
                            val localRate = localReader()
                            if (kotlin.math.abs(localRate - 1.0) > 0.01) localRate else mainReader()
                        }
                    }
                    localReader != null -> localReader
                    mainReader != null -> mainReader
                    else -> { { 1.0 } }
                }
            } else {
                mainSurfaces.rateReader(surface, true)
            }
        override fun allowVsyncDisplayLimit(): Boolean = !playerProcess
        override fun audio(): FrameMediaPolicy.Audio {
            val now = System.nanoTime()
            val active = synchronized(audioTracks) { audioTracks.isNotEmpty() }
            if (active) lastValidPcmAudioNs = now
            return resolveAudioEvidence(active, lastValidPcmAudioNs, now)
        }
        override fun log(event: String, detail: String) = this@FrameInterpolationFeatureInstaller.log(event, detail)
        override fun context(): android.content.Context? = ReflectAccess.currentApplication()
        override fun maxFps(): Int = maxFps
        override fun thermalControlEnabled(): Boolean = !disableThermalControl
        override fun diagnostics(): Boolean = gpuDiagnostics
        override fun presentLeadOverrideNs(): Long? = if (!verificationAllowed) null else runCatching {
            File(ReflectAccess.currentApplication()?.getExternalFilesDir(null), "$VERIFY_DIR/present-lead-us")
                .takeIf { it.isFile }?.readText()?.trim()?.toLong()?.coerceIn(0L, 40_000L)?.times(1_000L)
        }.getOrNull()
        override fun displayLimitHz(): Float? = displayLimit
        override fun onStatus(status: FrameStatus) = showStatus(status)

    }

    @Volatile private var lastStatusText: String? = null
    @Volatile private var lastStatusNs = 0L

    /**
     * 插帧状态提示（开关打开时）：在宿主主线程弹出短 Toast。同一文案 [STATUS_REPEAT_NS] 内只弹一次
     * （同一视频的 configure 重试、降档重建不会连弹）。专用播放进程没有 Activity，用普通文字 Toast。
     */
    private fun showStatus(status: FrameStatus) {
        if (!interpolationRequested) return
        val stage = when (status) {
            is FrameStatus.Active -> "active"
            is FrameStatus.Inactive -> status.reason.name.lowercase(java.util.Locale.ROOT)
        }
        log("status.$stage", status.toString())
        if (!statusToast) return
        val context = ReflectAccess.currentApplication() ?: return
        val text = runCatching { FrameStatus.text(status, if (playerProcess) InjectedUiLocale.messagesForSecondaryProcess(context) else InjectedUiLocale.messages(context)) }.getOrNull() ?: return
        val now = System.nanoTime()
        synchronized(this) {
            if (text == lastStatusText && now - lastStatusNs < STATUS_REPEAT_NS) return
            lastStatusText = text
            lastStatusNs = now
        }
        runCatching {
            android.os.Handler(android.os.Looper.getMainLooper()).post(HostThreadGuard.runnable("frame.status") {
                context.toast(text)
            })
        }
    }

    private fun log(event: String, detail: String) {
        if (::environment.isInitialized) runCatching { environment.logInfo("$ID.$event", "[BIL] frame $event $detail") }
        // 仅 debug 验证构建：模块日志按键去重，真机验证需要逐条事件与周期统计。
        if (verificationAllowed) runCatching { android.util.Log.i(VERIFY_TAG, "$event $detail") }
    }

    private fun clockProbeEnabled(): Boolean = verificationAllowed &&
        ReflectAccess.currentApplication()?.getExternalFilesDir(null)?.let {
            File(it, "$VERIFY_DIR/enable").isFile && File(it, "$VERIFY_DIR/clock-probe").isFile
        } == true

    private fun skipped(environment: HookEnvironment, reason: String): FeatureInstallResult {
        environment.reportStatus(STATUS, reason)
        return FeatureInstallResult.Skipped(reason)
    }

    private fun registerAudioTrackIfAbsent(track: AudioTrack, rate: Int, channels: Int, encoding: Int) {
        val bytes = pcmBytesPerSample(encoding) ?: return
        if (channels !in 1..MAX_AUDIO_CHANNELS ||
            rate !in FrameAudioDelay.MIN_SAMPLE_RATE..FrameAudioDelay.MAX_SAMPLE_RATE
        ) return
        val registered = synchronized(audioTracks) {
            if (audioTracks.containsKey(track)) {
                true
            } else {
                val created = runCatching { FrameAudioDelay(rate, channels, bytes) }.getOrNull()
                if (created != null) {
                    audioTracks[track] = created
                    true
                } else {
                    false
                }
            }
        }
        if (!registered) return
        synchronized(audioRates) {
            if (!audioRates.containsKey(track)) audioRates[track] = rate
        }
        lastValidPcmAudioNs = System.nanoTime()
    }

    private fun resetDisplayLimit(reason: String) {
        val previous = displayLimit
        displayLimit = null
        var clearedActive = false
        synchronized(configured) {
            for (decoder in configured.values) {
                if (decoder.attempt.displayLimitHz != null) clearedActive = true
                decoder.attempt.resetDisplayLimit()
            }
        }
        if (previous != null || clearedActive) {
            log("display.limit-reset", "reason=$reason prev=$previous")
        }
    }

    private fun currentDisplay(activity: Activity): android.view.Display? = runCatching {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            activity.display
        } else {
            @Suppress("DEPRECATION")
            activity.windowManager?.defaultDisplay
        } ?: activity.getSystemService(android.hardware.display.DisplayManager::class.java)
            ?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
    }.getOrNull()

    private fun ensureDisplayModeListener(context: android.content.Context) {
        if (!displayListenerRegistered.compareAndSet(false, true)) return
        runCatching {
            val appContext = context.applicationContext ?: context
            val manager = appContext.getSystemService(android.hardware.display.DisplayManager::class.java)
                ?: return@runCatching
            manager.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.mode?.let { mode ->
                synchronized(lastObservedModes) {
                    recordObservedDisplayMode(lastObservedModes, android.view.Display.DEFAULT_DISPLAY, mode.modeId, mode.refreshRate)
                }
            }
            val listener = object : android.hardware.display.DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) = Unit
                override fun onDisplayRemoved(displayId: Int) {
                    synchronized(lastObservedModes) { lastObservedModes.remove(displayId) }
                }
                override fun onDisplayChanged(displayId: Int) {
                    val mode = runCatching { manager.getDisplay(displayId)?.mode }.getOrNull() ?: return
                    val changed = synchronized(lastObservedModes) {
                        recordObservedDisplayMode(lastObservedModes, displayId, mode.modeId, mode.refreshRate)
                    }
                    if (changed && displayId == activeDisplayId) {
                        resetDisplayLimit("display.mode:$displayId:${mode.modeId}:${mode.refreshRate.toInt()}Hz")
                    }
                    if (changed) {
                        refreshTrackedWindowsOnDisplayChange()
                    }
                }
            }
            manager.registerDisplayListener(listener, android.os.Handler(android.os.Looper.getMainLooper()))
        }.onFailure {
            displayListenerRegistered.set(false)
        }
    }

    /**
     * Lightweight display listener dedicated to Auto HDR rotation / display capability invalidation.
     * Strictly isolated from 120Hz high-refresh window voting and `AudioTrack` hooks.
     */
    private fun ensureHdrDisplayListener(context: android.content.Context) {
        if (!hdrDisplayListenerRegistered.compareAndSet(false, true)) return
        runCatching {
            val appContext = context.applicationContext ?: context
            val manager = appContext.getSystemService(android.hardware.display.DisplayManager::class.java)
                ?: run {
                    hdrDisplayListenerRegistered.set(false)
                    return@runCatching
                }
            manager.getDisplay(activeDisplayId)?.let { initialDisplay ->
                lastObservedRotation = initialDisplay.rotation
            }
            val listener = object : android.hardware.display.DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) {
                    HostThreadGuard.run("frame_interp.hdr.display_added") {
                        VisualHdrCapabilities.invalidateProbe(displayId)
                    }
                }
                override fun onDisplayRemoved(displayId: Int) {
                    HostThreadGuard.run("frame_interp.hdr.display_removed") {
                        VisualHdrCapabilities.invalidateProbe(displayId)
                    }
                }
                override fun onDisplayChanged(displayId: Int) {
                    HostThreadGuard.run("frame_interp.hdr.display_changed") {
                        VisualHdrCapabilities.invalidateProbe(displayId)
                        if (displayId != activeDisplayId) return@run
                        runCatching {
                            activationExecutor.execute(HostThreadGuard.runnable("frame_interp.hdr.prewarm") {
                                VisualHdrCapabilities.prewarmDisplaySupport(appContext, displayId)
                            })
                        }
                        val newRotation = runCatching { manager.getDisplay(displayId)?.rotation }.getOrNull() ?: return@run
                        val prevRotation = lastObservedRotation
                        if (prevRotation != newRotation) {
                            lastObservedRotation = newRotation
                            if (prevRotation != -1) {
                                val snapshot = synchronized(bridges) { bridges.values.toList() }
                                for (bridge in snapshot) {
                                    bridge.onWindowGeometryChanged(null)
                                }
                            }
                        }
                    }
                }
            }
            manager.registerDisplayListener(listener, android.os.Handler(android.os.Looper.getMainLooper()))
        }.onFailure {
            hdrDisplayListenerRegistered.set(false)
        }
    }

    /**
     * Foldable panel transitions with `configChanges` may fire `onDisplayChanged` without `onPause`/`onResume`.
     * Reconcile tracked window attributes on the main thread so panel A's `preferredDisplayModeId` never lingers on panel B.
     */
    private fun refreshTrackedWindowsOnDisplayChange() {
        val snapshot = synchronized(displayRequests) {
            displayRequests.entries.map { it.key to it.value }
        }
        if (snapshot.isEmpty()) return
        val target = verificationTarget() ?: maxFps.takeIf { enabled && it > 60 }
        for ((activity, existing) in snapshot) {
            if (activity.isDestroyed || activity.isFinishing) continue
            val window = activity.window ?: continue
            val display = currentDisplay(activity) ?: continue
            val currentMode = display.mode ?: continue
            val currentKey = DisplayRequestKey(display.displayId, currentMode.physicalWidth, currentMode.physicalHeight)
            if (existing.key == null || existing.key == currentKey) continue
            activeDisplayId = display.displayId
            val attributes = window.attributes ?: continue
            val supportedModes = display.supportedModes
            val supportedModeIds = supportedModes?.map { it.modeId }?.toSet().orEmpty()
            val targetModeId = if (target != null && supportedModes != null) {
                selectPreferredDisplayModeId(
                    supportedModes.map {
                        DisplayModeCandidate(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate)
                    },
                    currentMode.physicalWidth,
                    currentMode.physicalHeight,
                    target
                )
            } else 0
            val targetRefreshRate = target?.toFloat() ?: 0f
            val decor = if (android.os.Build.VERSION.SDK_INT >= 35) window.peekDecorView() else null
            val currentRequestedFrameRate = if (android.os.Build.VERSION.SDK_INT >= 35) decor?.requestedFrameRate else null
            val targetRequestedFrameRate = if (android.os.Build.VERSION.SDK_INT >= 35 && target != null) targetRefreshRate else null
            val plan = DisplayRequestPolicy.planResume(
                existing = existing,
                currentKey = currentKey,
                currentModeId = attributes.preferredDisplayModeId,
                currentRefreshRate = attributes.preferredRefreshRate,
                currentRequestedFrameRate = currentRequestedFrameRate,
                targetModeId = targetModeId,
                targetRefreshRate = targetRefreshRate,
                targetRequestedFrameRate = targetRequestedFrameRate,
                supportedModeIds = supportedModeIds
            )
            synchronized(displayRequests) {
                if (displayRequests.containsKey(activity)) {
                    displayRequests[activity] = plan.baseline
                }
            }
            if (plan.writeWindowAttributes) {
                attributes.preferredDisplayModeId = targetModeId
                attributes.preferredRefreshRate = targetRefreshRate
                runCatching { window.attributes = attributes }
                    .onFailure { log("display.fold_reconcile.failed", it.javaClass.simpleName) }
            }
            if (plan.writeRequestedFrameRate && targetRequestedFrameRate != null && android.os.Build.VERSION.SDK_INT >= 35 && decor != null) {
                runCatching { decor.requestedFrameRate = targetRequestedFrameRate }
                    .onFailure { log("display.fold_rate.failed", it.javaClass.simpleName) }
            }
            resetDisplayLimit("display.fold:${display.displayId}:mode=$targetModeId")
        }
    }

    /** Releases the idle RIFE engine when no interpolation session is active. */
    internal fun releaseIfIdle(): Boolean = providerRoutes?.value?.rife?.releaseIfIdle() == true

    internal data class DisplayModeCandidate(
        val modeId: Int,
        val physicalWidth: Int,
        val physicalHeight: Int,
        val refreshRate: Float
    )

    internal data class DisplayRequestKey(
        val displayId: Int,
        val physicalWidth: Int,
        val physicalHeight: Int
    )

    internal data class DisplayRequestBaseline(
        val key: DisplayRequestKey?,
        val previousModeId: Int,
        val previousRefreshRate: Float,
        val previousRequestedFrameRate: Float?,
        val appliedModeId: Int = 0,
        val appliedRefreshRate: Float = 0f,
        val appliedRequestedFrameRate: Float? = null
    )

    internal data class DisplayResumePlan(
        val baseline: DisplayRequestBaseline,
        val writeWindowAttributes: Boolean,
        val writeRequestedFrameRate: Boolean,
        val displayChanged: Boolean
    )

    internal data class DisplayPausePlan(
        val restoreModeId: Int,
        val restoreRefreshRate: Float,
        val restoreRequestedFrameRate: Float?,
        val writeWindowAttributes: Boolean,
        val writeRequestedFrameRate: Boolean,
        val displayChanged: Boolean
    )

    internal object DisplayRequestPolicy {
        fun planResume(
            existing: DisplayRequestBaseline?,
            currentKey: DisplayRequestKey?,
            currentModeId: Int,
            currentRefreshRate: Float,
            currentRequestedFrameRate: Float?,
            targetModeId: Int,
            targetRefreshRate: Float,
            targetRequestedFrameRate: Float?,
            supportedModeIds: Set<Int> = emptySet()
        ): DisplayResumePlan {
            val modeValidOnCurrentDisplay = supportedModeIds.isEmpty() || currentModeId == 0 || currentModeId in supportedModeIds
            val safeCurrentModeId = if (modeValidOnCurrentDisplay) currentModeId else 0
            val safeCurrentRefreshRate = if (modeValidOnCurrentDisplay) currentRefreshRate else 0f
            val displayChanged = existing?.key != null && currentKey != null && existing.key != currentKey
            val base = when {
                existing == null -> DisplayRequestBaseline(
                    key = currentKey,
                    previousModeId = safeCurrentModeId,
                    previousRefreshRate = safeCurrentRefreshRate,
                    previousRequestedFrameRate = currentRequestedFrameRate
                )
                displayChanged -> DisplayRequestBaseline(
                    key = currentKey,
                    // Folding/switching panels retains WindowManager layout params; never latch our own or old panel's mode.
                    previousModeId = if (
                        !modeValidOnCurrentDisplay ||
                        (existing.appliedModeId != 0 && currentModeId == existing.appliedModeId) ||
                        (existing.previousModeId != 0 && currentModeId == existing.previousModeId)
                    ) 0 else currentModeId,
                    previousRefreshRate = if (
                        !modeValidOnCurrentDisplay ||
                        (existing.appliedRefreshRate > 0f && currentRefreshRate == existing.appliedRefreshRate) ||
                        (existing.previousRefreshRate > 0f && currentRefreshRate == existing.previousRefreshRate)
                    ) 0f else currentRefreshRate,
                    previousRequestedFrameRate = if (existing.appliedRequestedFrameRate != null && currentRequestedFrameRate == existing.appliedRequestedFrameRate) {
                        existing.previousRequestedFrameRate
                    } else currentRequestedFrameRate
                )
                else -> existing.copy(key = existing.key ?: currentKey)
            }
            val writeWindowAttributes = currentModeId != targetModeId || currentRefreshRate != targetRefreshRate
            val writeRequestedFrameRate = targetRequestedFrameRate != null && currentRequestedFrameRate != targetRequestedFrameRate
            return DisplayResumePlan(
                baseline = base.copy(
                    appliedModeId = targetModeId,
                    appliedRefreshRate = targetRefreshRate,
                    appliedRequestedFrameRate = targetRequestedFrameRate ?: base.appliedRequestedFrameRate
                ),
                writeWindowAttributes = writeWindowAttributes,
                writeRequestedFrameRate = writeRequestedFrameRate,
                displayChanged = displayChanged
            )
        }

        fun planPause(
            baseline: DisplayRequestBaseline,
            currentKey: DisplayRequestKey?,
            currentModeId: Int,
            currentRefreshRate: Float,
            currentRequestedFrameRate: Float?
        ): DisplayPausePlan {
            val displayChanged = baseline.key != null && currentKey != null && baseline.key != currentKey
            val restoreModeId = if (displayChanged) 0 else baseline.previousModeId
            val restoreRefreshRate = if (displayChanged) 0f else baseline.previousRefreshRate
            val restoreRequested = baseline.previousRequestedFrameRate
            val writeWindowAttributes = currentModeId != restoreModeId || currentRefreshRate != restoreRefreshRate
            val writeRequestedFrameRate = restoreRequested != null &&
                currentRequestedFrameRate != null &&
                currentRequestedFrameRate != restoreRequested
            return DisplayPausePlan(
                restoreModeId = restoreModeId,
                restoreRefreshRate = restoreRefreshRate,
                restoreRequestedFrameRate = restoreRequested,
                writeWindowAttributes = writeWindowAttributes,
                writeRequestedFrameRate = writeRequestedFrameRate,
                displayChanged = displayChanged
            )
        }
    }

    companion object {
        const val ID = "player_frame_interpolation"
        const val SR_ID = "player_super_resolution"
        const val HDR_ID = "player_auto_hdr"
        private const val STATUS = "player_frame_interpolation"
        private const val SR_STATUS = "player_super_resolution"
        private const val HDR_STATUS = "player_auto_hdr"
        private const val ADAPTER = "tv.danmaku.videoplayer.coreV2.adapter.ijk.IjkMediaPlayAdapter"
        private const val MEDIA_PLAY_CONTEXT = "tv.danmaku.videoplayer.coreV2.MediaPlayContextImpl"
        private const val PLAYER = "tv.danmaku.ijk.media.player.IjkMediaPlayer"
        private const val PLAYER_CONFIGURATION = "tv.danmaku.biliplayerv2.PlayerConfiguration"
        private const val VIDEO_RENDER_LAYER_TYPE = "tv.danmaku.render.core.IVideoRenderLayer\$Type"
        private const val SURFACE_VIDEO_RENDER_LAYER = "tv.danmaku.render.core.SurfaceVideoRenderLayer"
        private val HDR_IJK_OPTION_CLASSES = listOf(
            "tv.danmaku.ijk.media.player.services.IjkMediaPlayerItemClient",
            "tv.danmaku.ijk.media.player.IIjkMediaPlayerItem\$Stub\$Proxy",
            PLAYER
        )

        internal fun isMainPlayerOptionTarget(
            playerProcess: Boolean,
            isServiceItemClient: Boolean,
            inMainOp: Boolean,
            inMainDisplay: Boolean,
            trackedMainPlayerOwner: Boolean
        ): Boolean = playerProcess || isServiceItemClient || inMainOp || inMainDisplay || trackedMainPlayerOwner

        internal fun isDisallowedRenderLayerFlagGetterName(methodName: String): Boolean {
            if (!methodName.startsWith("is") && !methodName.startsWith("get") && !methodName.startsWith("has")) {
                return false
            }
            return methodName.contains("Panorama", ignoreCase = true) ||
                methodName.contains("Panoramic", ignoreCase = true) ||
                methodName.contains("Vr", ignoreCase = true) ||
                methodName.contains("Float", ignoreCase = true) ||
                methodName.contains("Mini", ignoreCase = true) ||
                methodName.contains("SmallWindow", ignoreCase = true) ||
                methodName.contains("Pip", ignoreCase = true) ||
                methodName.contains("ExternalRender", ignoreCase = true)
        }

        internal fun shouldForceSurfaceViewRenderLayer(
            playerTypeName: String?,
            disallowedFlagActive: Boolean
        ): Boolean {
            if (disallowedFlagActive) return false
            if (playerTypeName.isNullOrBlank()) return true
            return when {
                playerTypeName.equals("Multi", ignoreCase = true) -> false
                playerTypeName.contains("Float", ignoreCase = true) -> false
                playerTypeName.contains("Mini", ignoreCase = true) -> false
                playerTypeName.contains("Pip", ignoreCase = true) -> false
                playerTypeName.contains("Small", ignoreCase = true) -> false
                playerTypeName.contains("Preview", ignoreCase = true) -> false
                playerTypeName.contains("Story", ignoreCase = true) -> false
                playerTypeName.contains("Feed", ignoreCase = true) -> false
                playerTypeName.contains("Inline", ignoreCase = true) -> false
                playerTypeName.contains("Banner", ignoreCase = true) -> false
                playerTypeName.contains("Panorama", ignoreCase = true) -> false
                playerTypeName.contains("Vr", ignoreCase = true) -> false
                else -> true
            }
        }
        private const val VERIFY_DIR = "innocent-frame-verify"
        private const val MAIN_PROCESS = "tv.danmaku.bili"
        private const val PLAYER_PROCESS = "tv.danmaku.bili:ijkservice"
        private const val CLIENT = "tv.danmaku.ijk.media.player.services.IjkMediaPlayerClient"
        private const val VERIFY_TAG = "InnocentFrame"
        private const val CONFIGURE_TICKET = "innocent.frame.configure.ticket"
        private const val CONFIGURE_SCOPE = "innocent.frame.configure.scope"
        private const val HOST_OUTPUT_CHANGE = "innocent.frame.host-output-change"
        private const val HOST_OUTPUT_BORROW = "innocent.frame.host-output-borrow"
        private const val DEFERRED_OUTPUT_BIND = "innocent.frame.deferred-output-bind"
        private const val STOP_BRIDGE = "innocent.frame.stop.bridge"
        private const val DROPPED = "innocent.frame.audio.dropped"
        private const val STATUS_REPEAT_NS = 4_000_000_000L
        internal const val AUDIO_RELEASE_GRACE_NS = 2_000_000_000L
        internal const val MAX_UNVERIFIED_REPROBES = 3
        internal const val UNVERIFIED_REPROBE_MIN_INTERVAL_NS = 5_000_000_000L
        private const val MAX_AUDIO_CHANNELS = 8
        internal const val MAX_TRACKED_DISPLAYS = 8

        internal fun shouldAllowUnverifiedReprobe(
            attempts: Int,
            lastAttemptNs: Long,
            nowNs: Long
        ): Boolean {
            if (attempts >= MAX_UNVERIFIED_REPROBES) return false
            if (lastAttemptNs != 0L && nowNs >= lastAttemptNs &&
                (nowNs - lastAttemptNs) < UNVERIFIED_REPROBE_MIN_INTERVAL_NS
            ) {
                return false
            }
            return true
        }

        internal fun recordObservedDisplayMode(
            observed: LinkedHashMap<Int, Pair<Int, Float>>,
            displayId: Int,
            modeId: Int,
            refreshRate: Float,
            maxEntries: Int = MAX_TRACKED_DISPLAYS
        ): Boolean {
            val previous = observed.remove(displayId)
            observed[displayId] = modeId to refreshRate
            while (observed.size > maxEntries) {
                val iterator = observed.entries.iterator()
                if (!iterator.hasNext()) break
                iterator.next()
                iterator.remove()
            }
            return previous == null ||
                previous.first != modeId ||
                kotlin.math.abs(previous.second - refreshRate) > 0.5f
        }
        private val REFRESH_RATE_ACTIVITIES = setOf(
            "com.bilibili.ship.theseus.detail.UnitedBizDetailsActivity",
            "com.bilibili.ship.theseus.playlist.UnitedBizPlaylistActivity",
            "com.bilibili.video.videodetail.VideoDetailsActivity",
            "com.bilibili.video.story.StoryVideoActivity",
            "com.bilibili.bangumi.ui.page.detail.BangumiDetailActivityV3",
            "com.bilibili.ogv.infra.player.OgvPlayerActivity"
        )

        internal fun isRefreshRateRequestActivity(className: String): Boolean {
            if (className in REFRESH_RATE_ACTIVITIES) return true
            if (className.startsWith("kntr.common.compose.launcher.")) {
                return className.substringAfterLast('.').endsWith("VertexActivity")
            }
            if (!className.startsWith("com.bilibili.")) return false
            val simple = className.substringAfterLast('.')
            return simple.startsWith("UnitedBizDetailsActivity") ||
                simple.startsWith("BangumiDetailActivity") ||
                simple.startsWith("StoryVideoActivity") ||
                simple.startsWith("VideoDetailsActivity") ||
                simple == "OgvPlayerActivity"
        }

        internal fun shouldDeferRoutePublish(
            provider: FrameRifePluginProvider?,
            verifying: Boolean,
            bootstrapSettled: Boolean
        ): Boolean = provider == null && !verifying && !bootstrapSettled

        internal fun pcmBytesPerSample(encoding: Int): Int? = when (encoding) {
            2 -> 2 // ENCODING_PCM_16BIT
            3 -> 1 // ENCODING_PCM_8BIT
            4, 22 -> 4 // ENCODING_PCM_FLOAT, ENCODING_PCM_32BIT
            21 -> 3 // ENCODING_PCM_24BIT_PACKED
            else -> null
        }

        internal fun resolveAudioEvidence(
            hasActivePcmTrack: Boolean,
            lastValidPcmNs: Long,
            nowNs: Long,
            graceNs: Long = AUDIO_RELEASE_GRACE_NS
        ): FrameMediaPolicy.Audio {
            val withinGrace = lastValidPcmNs != 0L && nowNs >= lastValidPcmNs && (nowNs - lastValidPcmNs) <= graceNs
            return if (hasActivePcmTrack || withinGrace) {
                FrameMediaPolicy.Audio(
                    output = FrameMediaPolicy.AudioOutput.PCM,
                    offloaded = FrameMediaPolicy.Evidence.NO,
                    tunneled = FrameMediaPolicy.Evidence.NO
                )
            } else {
                FrameMediaPolicy.Audio()
            }
        }

        internal fun canRegisterAudioTrack(
            initialized: Boolean,
            offloaded: Boolean,
            usage: Int?,
            streamType: Int,
            encoding: Int,
            channels: Int,
            sampleRate: Int
        ): Boolean {
            if (!initialized || offloaded) return false
            val usageAllowed = if (usage != null) {
                usage == android.media.AudioAttributes.USAGE_MEDIA ||
                    usage == android.media.AudioAttributes.USAGE_UNKNOWN
            } else {
                streamType == android.media.AudioManager.STREAM_MUSIC
            }
            if (!usageAllowed) return false
            if (pcmBytesPerSample(encoding) == null) return false
            if (channels !in 1..MAX_AUDIO_CHANNELS ||
                sampleRate !in FrameAudioDelay.MIN_SAMPLE_RATE..FrameAudioDelay.MAX_SAMPLE_RATE
            ) return false
            return true
        }

        internal fun selectPreferredDisplayModeId(
            modes: List<DisplayModeCandidate>,
            physicalWidth: Int,
            physicalHeight: Int,
            target: Int
        ): Int {
            val matchingSize = modes.filter {
                it.physicalWidth == physicalWidth &&
                    it.physicalHeight == physicalHeight &&
                    it.refreshRate.isFinite() &&
                    it.refreshRate >= target - 0.5f
            }
            if (matchingSize.isEmpty()) return 0
            val integerMultiple = matchingSize.filter { mode ->
                val ratio = mode.refreshRate / target
                val nearest = kotlin.math.round(ratio)
                nearest >= 1f && kotlin.math.abs(ratio - nearest) < 0.02f
            }.minByOrNull { kotlin.math.abs(it.refreshRate - target) }
            if (integerMultiple != null) return integerMultiple.modeId
            return matchingSize.minByOrNull { it.refreshRate }?.modeId ?: 0
        }
    }
}
