// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.SettingsUiSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 插帧准入门控、模式策略与温控保护的源码契约护栏。
 */
class FrameInterpolationEntryAndPolicyContractTest {
    private val dir = "hook/feature/interpolation"

    @Test
    fun `entry gate defers only runtime conditions, isolates backend access, and ships compressed native archive`() {
        val gate = SourceContract.read("$dir/FrameInterpolationEntryGate.kt")
        assertTrue(gate.contains("const val DEVICE_VALIDATION_RECORDED = true"))
        assertTrue(gate.contains("const val HOST_INTEGRATION_AVAILABLE = true"))
        val production = gate.after("fun production(").before("fun entryOpen(")
        assertTrue(production.contains("modelVerified = false"))
        assertTrue(production.contains("mediaPermit = false"))
        assertTrue(production.contains("inferenceWithinBudget = false"))
        assertFalse(production.contains("deviceValidated"))
        val runtime = gate.after("val RUNTIME_ENFORCED").before("fun evaluate(")
        assertEquals(4, Regex("Condition\\.").findAll(runtime).count())
        assertTrue(gate.after("fun entryOpen(").contains("production(nativeReady).missing.all { it in RUNTIME_ENFORCED }"))

        val engine = SourceContract.read("$dir/FrameInterpolationEngineHolder.kt")
        assertTrue(engine.contains("if (native != FrameInterpolationNative.Status.READY) { fail(\"native:\$native\"); return }"))
        assertTrue(engine.contains("fail(\"model:\${opened.status}\""))
        assertTrue(engine.contains("if (maxPixels == 0L) { fail(\"capability\", FramePreparationRetry.Work.CAPABILITY); return }"))
        assertTrue(engine.contains("native == FrameInterpolationNative.Status.UNSUPPORTED_ABI ||"))
        assertTrue(engine.contains("native == FrameInterpolationNative.Status.RESTART_REQUIRED"))
        assertTrue(engine.contains("retryIfDue(newPlayback = false)"))
        val cache = SourceContract.read("$dir/FrameModelCache.kt")
        assertTrue(cache.contains("FrameModelSpec.matches("))
        val bridge = SourceContract.read("$dir/FrameCaptureBridge.kt")
        assertTrue(bridge.contains("if (resolution.permit == null) {"))
        val routes = SourceContract.read("$dir/FramePlaybackRoutes.kt")
        val open = routes.after("fun attach(")
        val qcom = open.indexOf("FrameQcomBridge.create(")
        val rife = open.indexOf("rife.warmUp(")
        assertTrue(qcom >= 0 && rife > qcom)
        val ahb = open.indexOf("FrameQcomBridge.createRife(")
        val rgb = open.indexOf("FrameCaptureBridge.create(")
        assertTrue(ahb > qcom && rgb > ahb)
        assertTrue(open.before("FrameQcomBridge.createRife(").contains("attempt.claimRifeAhb(rife.ahbCandidateLoaded())"))
        assertTrue(open.before("rife.warmUp(").contains("return Result.Attached(qcom, \"qcom\")"))
        assertTrue(open.contains("rife.warmUp(windowOnly = !attempt.rifeAhbTried && target != null && windowColor != null)"))
        assertFalse(open.before("FrameQcomBridge.create(").contains("FrameInterpolationNative.prepare("))

        val forbidden = listOf(
            "FrameInterpolationSession(", "FrameTimeline(", "FrameBufferLedger(",
            "openFromPlugin(", "FrameInterpolationNative.prepare("
        )
        val sources = SourceContract.allMainKotlinSources()
        assertTrue("scan root must cover the hook entry", sources.any { it.first == "hook/HookEntry.kt" })
        val offenders = sources.asSequence()
            .filterNot { (path, _) -> path.startsWith("$dir/") }
            .filter { (_, text) -> forbidden.any(text::contains) }
            .map { (path, _) -> path }
            .toList()
        assertEquals(emptyList<String>(), offenders)

        listOf(
            "FrameBufferLedger.kt", "FramePresentationRecovery.kt", "FrameInterpolationSession.kt",
            "FrameInterpolationEntryGate.kt"
        ).forEach { name ->
            val source = SourceContract.read("$dir/$name")
            assertFalse(name, source.contains(".prepare("))
            assertFalse(name, source.contains("System.load"))
        }
        assertTrue(gate.contains("FrameInterpolationNative.available"))

        val hook = SourceContract.read("hook/HookEntry.kt")
        val wiring = hook.after("FrameInterpolationFeatureInstaller(").before("moduleApk =")
        assertTrue(wiring.contains("FeaturePreferences.PLAYER_FRAME_INTERPOLATION, false) &&"))
        assertTrue(wiring.contains("FrameInterpolationEntryGate.entryOpen()"))
        assertTrue(wiring.contains("verificationAllowed = com.Bilibili_Innocent_Lab.xposedmodule.BuildConfig.DEBUG"))

        val installer = SourceContract.read("$dir/FrameInterpolationFeatureInstaller.kt")
        val install = installer.after("override fun install(environment: HookEnvironment)")
        val guard = install.indexOf("if (!anyVisualEnabled && !verificationAllowed) return skipped(environment, \"disabled\")")
        assertTrue(guard >= 0)
        assertTrue(guard < install.indexOf("registrar."))
        val capIds = installer.after("override val capabilityIds: List<String>").before("private val mainSurfaces")
        assertTrue(capIds.contains("if (interpolationRequested) add(ID)"))
        assertTrue(capIds.contains("if (srConfig.enabled) add(SR_ID)"))
        assertTrue(capIds.contains("if (hdrConfig.enabled) add(HDR_ID)"))
        assertTrue(install.contains("if (((enabled && maxFps > 60) || verificationAllowed) && !playerProcess)"))
        assertTrue(install.contains("if (interpolationRequested) {\n            hook(\"audio.ctor\") { installAudio(registrar) }") ||
            install.contains("if (interpolationRequested) {\r\n            hook(\"audio.ctor\") { installAudio(registrar) }"))
        assertTrue(install.contains("environment.capabilityEvidence?.invoke(SR_ID, FeatureInstallResult.Installed(hooks, complete = srComplete))"))
        assertTrue(install.contains("return FeatureInstallResult.Skipped(\"interpolation_disabled\")"))
        val showStatusFn = installer.after("private fun showStatus(status: FrameStatus)")
            .before("private fun log(event: String, detail: String)")
        assertTrue(showStatusFn.contains("if (!interpolationRequested) return"))
        val activation = installer.after("private fun activate(apk: File)").before("private val bridgeHost")
        assertTrue(activation.contains("verificationAllowed && external != null && File(external, \"\$VERIFY_DIR/enable\").isFile"))
        assertTrue(activation.contains("val external = if (verificationAllowed) host.getExternalFilesDir(null) else null"))
        assertTrue(activation.contains("if (verifying && debugModel != null && File(debugModel, FrameModelSpec.WEIGHTS.fileName).isFile) debugModel"))
        assertTrue(activation.contains("FrameInterpolationProviderBridge.addListener"))
        assertFalse(activation.contains("holder.warmUp()"))
        val fastActivation = activation.before("private fun prepareActivation(")
        assertFalse(fastActivation.contains("getExternalFilesDir"))
        assertFalse(fastActivation.contains(".isFile"))
        assertTrue(fastActivation.contains("activationExecutor.execute"))
        listOf(
            "FrameInterpolationFeatureInstaller.kt", "FrameInterpolationEngineHolder.kt", "FrameCaptureBridge.kt",
            "FrameModelCache.kt", "FrameModelSpec.kt"
        ).forEach {
            val source = SourceContract.read("$dir/$it")
            assertFalse(it, source.contains("java.net.") || source.contains("HttpURLConnection") || source.contains("okhttp"))
        }

        assertTrue(installer.contains("\"tv.danmaku.videoplayer.coreV2.adapter.ijk.IjkMediaPlayAdapter\""))
        val surface = installer.after("hook(\"surface\")").before("hook(\"speed\")")
        assertTrue(surface.contains("playerProcess || inMainDisplay.active"))
        assertTrue(surface.contains("\"setDisplay\", SurfaceHolder::class.java"))
        assertTrue(surface.contains("mainSurfaces.bind(owner, surface, playerProcess || inMainDisplay.active)"))
        assertTrue(installer.contains("private const val PLAYER_PROCESS = \"tv.danmaku.bili:ijkservice\""))
        val client = installer.after("if (client != null) {").before("hook(\"speed\")")
        assertTrue(client.contains("listOf(\"setSurface\", \"_setVideoSurface\")"))
        assertTrue(client.contains("registrar.exact(\"\$ID.client.\$method\", client, method, Surface::class.java)"))
        val rate = client.after("hook(\"client.speed\")")
        assertTrue(rate.contains("\"setPropertyFloat\", Int::class.javaPrimitiveType!!, Float::class.javaPrimitiveType!!"))
        assertTrue(rate.contains("if (hasThrowable || argOrNull(0) != IJK_PLAYBACK_RATE) return@after"))
        assertTrue(rate.contains("mainSurfaces.updateSpeed(owner, rate"))
        val configure = installer.after("hook(\"configure\")").before("hook(\"flush\")")
        assertTrue(configure.contains("if (!playerProcess && !mainSurfaces.contains(display))"))
        assertTrue(configure.contains("if (!mime.startsWith(\"video/\"))"))
        assertTrue(configure.contains("FrameCodecConfigureShape.cryptoIndex(method.parameterTypes.map { it.name })"))
        assertTrue(configure.contains("decoderGeneration.commit(codec, ticket)"))
        assertTrue(configure.contains("argOrNull(cryptoIndex)"))
        val configureBefore = configure.after("before {").before("after {")
        val guardNested = configureBefore.indexOf("if (inConfigure.active) return@before")
        val detachExisting = configureBefore.indexOf("if (configured.containsKey(codec)) detachDecoder(codec)?.close()")
        assertTrue(
            "nested MediaCodec.configure delegation must be ignored before detaching an outer registration",
            guardNested in 0 until detachExisting
        )
        assertTrue(configureBefore.contains("inConfigure.enter()"))
        assertTrue(configureBefore.contains("setObjectExtra(CONFIGURE_SCOPE, java.lang.Boolean.TRUE)"))
        val configureAfter = configure.after("after {").before("hook(\"start\")")
        assertTrue(configureAfter.contains("if (getObjectExtra(CONFIGURE_SCOPE) != java.lang.Boolean.TRUE) return@after"))
        assertTrue(configureAfter.after("finally {").contains("inConfigure.leave()"))

        val build = SourceContract.readRepoFile("app/build.gradle.kts")
        val verifyTask = build.after("abstract class VerifyMediaApk").before("val abis = zip.entries()")
        listOf(
            "\"Lai/onnxruntime/\"",
            "\"Lio/github/jichuo1/meguviz/media/\"",
            "\"/libonnxruntime.so\"",
            "\"/libmeguviz_media_rife_ncnn.so\"",
            "\"/libmeguviz_qcom_motion.so\"",
            "\"/libbil_frame_window.so\"",
            "\"/VisionTool.zip\""
        ).forEach { forbiddenAsset ->
            assertTrue("VerifyMediaApk must block leaked asset $forbiddenAsset", verifyTask.contains(forbiddenAsset))
        }

        val probe = installer.after("private fun clockProbeEnabled()").before("private fun skipped(")
        assertTrue(probe.contains("verificationAllowed &&"))
        assertTrue(probe.contains("clock-probe"))
        val fault = installer.after("override fun rejectClockForVerification()").before("override fun setAudioDelayUs(")
        assertTrue(fault.contains("if (!verificationAllowed) return false"))
        assertTrue(fault.contains("reject-clock"))
        val clockProbe = SourceContract.read("$dir/FramePlayerClockProbe.kt")
        assertFalse(clockProbe.contains("ClockSnapshot"))
        assertFalse(clockProbe.contains("updateClock("))
        assertTrue(clockProbe.contains("WeakReference(target)"))
    }

    @Test
    fun `mode policy routes forced mode without crossing backends and respects qcom color eligibility`() {
        val entry = SourceContract.read("hook/HookEntry.kt").after("FrameInterpolationFeatureInstaller(")
            .before("featureInstallCoordinator.installAll(")
        assertTrue(entry.contains("forceMode = prefs.getBoolean(FeaturePreferences.PLAYER_FRAME_INTERPOLATION_FORCE_MODE, false)"))
        assertTrue(entry.contains("FeaturePreferences.PLAYER_FRAME_INTERPOLATION_MODE"))

        val installer = SourceContract.read("$dir/FrameInterpolationFeatureInstaller.kt")
        val activation = installer.after("private fun prepareActivation(").before("private val bridgeHost")
        assertTrue(activation.contains("FrameInterpolationModePolicy(forceMode, forcedMode)"))
        assertTrue(activation.contains("FrameGpuCapabilityProbe.probeDetailed(provider)"))
        assertTrue(activation.contains("bypassFrameBudget = modePolicy.bypassFrameBudget"))
        assertTrue(activation.contains("FramePlaybackRoutes("))
        assertTrue(activation.contains("rife = holder"))
        assertTrue(activation.contains("strategy = routeStrategy"))
        assertTrue(activation.contains("strategy=\${routeStrategy.logName}"))

        val fastActivate = installer.after("private fun activate(").before("private fun prepareActivation(")
        assertFalse(
            "UI/hook thread activation must never probe Vulkan directly",
            fastActivate.contains("FrameGpuCapabilityProbe.probe(") ||
                fastActivate.contains("FrameGpuCapabilityProbe.probeDetailed(")
        )

        val routes = SourceContract.read("$dir/FramePlaybackRoutes.kt")
        val attach = routes.after("fun attach(").before("fun rifeCanAdvance(")
        assertTrue(attach.contains("if (!attempt.rifeOnly && strategy.allowsQcom)"))
        assertTrue(attach.contains("if (!strategy.allowsRife)"))
        assertTrue(attach.contains("if (!isCurrent() || !strategy.allowsRife) return attachSrOnly()"))
        val attachSrOnly = attach.after("fun attachSrOnly(): Result {").before("if (!interpolationEnabled)")
        assertTrue(attachSrOnly.contains("if (!srConfig.enabled && !hdrEligibleForSurface)"))
        assertTrue(attachSrOnly.contains("VisualStreamEligibility.evaluateAttach("))
        assertTrue(attachSrOnly.contains("hdrActive = hdrEligibleForSurface"))
        val srOnlySetup = installer.after("if (!interpolationActive) {").before("val debugModel =")
        assertTrue(srOnlySetup.contains("interpolationEnabled = false"))
        assertFalse(srOnlySetup.contains("ensureDisplayModeListener"))
        assertTrue(activation.contains("if (interpolationActive) ensureDisplayModeListener(host)"))
        assertTrue(attach.contains("FrameCaptureBridge.Config(bypassFrameBudget = strategy.bypassFrameBudget)"))

        val qcom = SourceContract.read("$dir/FrameQcomBridge.kt")
        assertTrue(qcom.contains("!bypassFrameBudget && ++failures >= MAX_MISSES"))
        assertTrue(qcom.contains("!bypassFrameBudget && failures >= MAX_MISSES"))

        val ahb = SourceContract.read("$dir/FrameRifeAhbBackend.kt")
        assertTrue(
            ahb.after("fun open(").before("engine.openAhbWindow(")
                .contains("bypassFrameBudget = bypassFrameBudget")
        )

        val engine = SourceContract.read("$dir/FrameInterpolationEngineHolder.kt")
        assertTrue(
            engine.after("private fun measureCapability(").before("if (maxPixels == 0L)")
                .contains("bypassFrameBudget")
        )
        assertTrue(
            engine.after("private fun observeLoad(").before("val now = System.nanoTime()")
                .contains("if (bypassFrameBudget) return")
        )

        val captureBridge = SourceContract.read("$dir/FrameCaptureBridge.kt")
        assertTrue(captureBridge.contains("fallbackOnFrameDrops = !config.bypassFrameBudget"))
        assertTrue(captureBridge.contains("ignoreInferenceBudget = config.bypassFrameBudget"))

        val ui = SourceContract.read("ui/activity/PlayerFrameInterpolationPresenter.kt")
        assertTrue(ui.contains("bindFavoriteSwitch(this, forceModeKey)"))
        assertTrue(ui.contains("bindSettingDependency(this, \"player.frame_interpolation.mode\")"))
        assertTrue(ui.contains("showFrameInterpolationModeDialog("))
        assertTrue(
            ui.after("fun stopObserving()").before("fun startObserving()")
                .contains("unregisterOnSharedPreferenceChangeListener")
        )
        assertFalse(
            "PlayerFrameInterpolationPresenter must never unconditionally reset GPU probe cache on refresh",
            ui.contains("FrameGpuCapabilityProbe.resetCache(")
        )
        assertTrue(
            "PlayerFrameInterpolationPresenter must bind local provider and probe against the locked instance",
            ui.contains("MediaPluginUiStatus.bindLocalFramePluginForProbe(") &&
                ui.contains("FrameGpuCapabilityProbe.probeDetailed(")
        )
        assertTrue(
            "PlayerFrameInterpolationPresenter must prune stale generation tokens in inspectAsync callback",
            ui.contains("if (!probeCoordinator.isCurrent(token)) return@inspectAsync")
        )
        assertTrue(
            "PlayerFrameInterpolationPresenter must guard executor submission and handle submit() == false rejection",
            ui.contains("probeCoordinator.submitWithGuard(") &&
                ui.contains("submit = { task -> framePluginUiExecutor.submit(task) }") &&
                ui.contains("onRejected =")
        )
        assertFalse(
            "PlayerFrameInterpolationPresenter must not invoke unguarded framePluginUiExecutor.submit outside submitWithGuard",
            ui.replace("submit = { task -> framePluginUiExecutor.submit(task) }", "")
                .contains("framePluginUiExecutor.submit")
        )
        assertTrue(
            "PlayerFrameInterpolationPresenter must observe MediaPluginUiChangeBus and handle already-attached views",
            ui.contains("MediaPluginUiChangeBus.subscribe(OFFICIAL_RIFE_PLUGIN_ID)") &&
                ui.contains("if (isAttachedToWindow)")
        )

        val coordinatorCode = SourceContract.read("ui/activity/FramePluginProbeCoordinator.kt")
        val submitGuard = coordinatorCode.after("fun submitWithGuard(").before("fun onSubmitRejected(")
        assertTrue(
            "submitWithGuard must handle submit() returning false via onSubmitRejected",
            submitGuard.contains("if (!accepted)") && submitGuard.contains("onSubmitRejected(token")
        )
        val rejectedFn = coordinatorCode.after("fun onSubmitRejected(").before("fun complete(")
        assertTrue(
            "onSubmitRejected must reset inFlight to false so UI never wedges",
            rejectedFn.contains("inFlight = false")
        )

        val dialog = SourceContract.read("ui/activity/PlayerPickerDialogs.kt")
            .after("internal fun MainActivity.showFrameInterpolationModeDialog(")
            .before("val listCap =")
        assertTrue(dialog.contains("text = getString(R.string.player_frame_mode)"))
        assertTrue(dialog.contains("FrameInterpolationMode.supportedCandidates(capabilities)"))
        assertTrue(dialog.contains("player_frame_mode_download_model_action"))

        val probe = SourceContract.read("$dir/FrameGpuCapabilityProbe.kt")
        assertFalse(probe.contains("telemetry"))
        assertFalse(probe.contains("Telemetry"))

        assertTrue(attach.contains("val qcomColor = qcomColorEligible(signal, decodedSignal)"))
        assertTrue(attach.contains("if (target != null && qcomColor && isCurrent())"))
        val qcomArgs = attach.after("FrameQcomBridge.create(").before("initialColorStandard")
        assertTrue(qcomArgs.contains("source, host"))
        assertFalse(qcomArgs.contains("merged"))
        val rifeArgs = attach.after("FrameQcomBridge.createRife(").before("{ outputWidth")
        assertTrue(rifeArgs.contains("source,"))
        assertFalse(rifeArgs.contains("merged"))

        val createFn = qcom.after("fun create(").before("fun createRife(")
        assertTrue(createFn.contains("!supportsSdrWindowColorStandard(initialColorStandard)"))
        assertFalse(createFn.contains("COLOR_STANDARD_BT709"))

        val captureFn = qcom.after("private fun capture(").before("private val pollTask")
        assertTrue(qcom.after("override fun onPublished()").before("private fun openBackend(")
            .contains("fail(\"window_size\")"))
        assertTrue(captureFn.contains("fail(\"window_size\")"))
        assertTrue(captureFn.contains("is RuntimeEligibility.MediaRejected -> { fail(\"media:\${check.reason}\", FrameStatus.forMediaReason(check.reason))"))
        assertTrue(captureFn.contains("RuntimeEligibility.ColorChanged -> { fail(\"color_changed\"); return }"))
        assertTrue(captureFn.contains("RuntimeEligibility.SourceSizeChanged -> { fail(\"source_size\"); return }"))
    }

    @Test
    fun `thermal control defaults on and only confirmed dialog action persists bypass`() {
        val entry = SourceContract.read("hook/HookEntry.kt").after("FrameInterpolationFeatureInstaller(")
            .before("featureInstallCoordinator.installAll(")
        assertTrue(entry.contains("disableThermalControl = prefs.getBoolean(FeaturePreferences.PLAYER_FRAME_INTERPOLATION_DISABLE_THERMAL_CONTROL, false)"))
        val installer = SourceContract.read("$dir/FrameInterpolationFeatureInstaller.kt")
        assertTrue(installer.contains("private val disableThermalControl: Boolean = false"))
        assertTrue(installer.contains("override fun thermalControlEnabled(): Boolean = !disableThermalControl"))
        val bridge = SourceContract.read("$dir/FrameCaptureBridge.kt")
        assertTrue(bridge.contains("fun thermalControlEnabled(): Boolean = true"))
        val temperature = bridge.after("// 温控：").before("session.tick(now)")
        assertTrue(temperature.contains("FrameThermalControl.pauseHeadroom(host.thermalControlEnabled()) { power?.thermalHeadroom(now) }"))

        val ui = SourceContract.read("ui/activity/PlayerFrameInterpolationPresenter.kt")
            .after("val thermalKey = FeaturePreferences.PLAYER_FRAME_INTERPOLATION_DISABLE_THERMAL_CONTROL")
            .before("val statusKey = FeaturePreferences.PLAYER_FRAME_INTERPOLATION_STATUS_TOAST")
        val listener = ui.after("setOnCheckedChangeListener { button, checked ->")
        assertTrue(listener.contains("applyModeledToggle(thermalKey, checked, button)"))
        val route = SettingsUiSource.function("requestSettingCommand")
        assertTrue(route.contains("descriptor.storageKey == FeaturePreferences.PLAYER_FRAME_INTERPOLATION_DISABLE_THERMAL_CONTROL"))
        assertTrue(route.contains("requestThermalControlSetting(id, requested, anchor)"))
        val command = SettingsUiSource.function("requestThermalControlSetting")
        val rollback = command.indexOf("(anchor as? MaterialSwitch)?.renderModelState(store.state(id))")
        val confirmation = command.indexOf("showFrameInterpolationThermalConfirmDialog")
        assertTrue(
            "The animation anchor must show confirmed state before the dialog is created",
            rollback >= 0 && confirmation > rollback
        )
        assertTrue(command.contains("if (requested) showFrameInterpolationThermalConfirmDialog(anchor) { save(true) }"))
        assertTrue(command.contains("else save(false)"))
        val save = SettingsUiSource.functions(command, "save").single()
        assertTrue(save.contains("settingsState.persistBoolean("))
        assertTrue(save.contains("key = key"))
        assertTrue(save.contains("previous = previous"))
        assertTrue(save.contains("requested = value"))
        assertTrue(save.contains("verifyReadback = true"))
        assertTrue(save.contains(").confirmed"))
        val stateHolder = SourceContract.read("ui/activity/SettingsStateHolder.kt")
            .after("fun persistBoolean(").before("fun persistRegisteredBoolean(")
        assertTrue(stateHolder.contains("SettingWritePolicy.attemptBoolean("))
        val policy = SourceContract.read("ui/activity/SettingWritePolicy.kt")
        val attempt = policy.after("fun attempt(").before("fun <T> attemptValue(")
        assertTrue(attempt.contains("Outcome(requested, null)"))
        assertTrue(attempt.contains("Outcome(previous, failure)"))
        val attemptBool = policy.after("fun attemptBoolean(").before("fun attemptString(")
        assertTrue(attemptBool.contains("preferences.edit().putBoolean(key, requested)"))
        assertTrue(attemptBool.contains("check(preferences.getBoolean(key, !requested) == requested)"))
        assertFalse("No write may escape the confirmation's save command", command.replace(save, "").contains("putBoolean("))
        assertFalse("No persistBoolean may escape the confirmation's save command", command.replace(save, "").contains("persistBoolean("))
        val dialog = SourceContract.read("ui/activity/PlayerPickerDialogs.kt")
            .after("internal fun MainActivity.showFrameInterpolationThermalConfirmDialog(")
            .before("/** apply()")
        val cancel = dialog.after("R.string.dialog_cancel").before("R.string.player_frame_thermal_confirm_accept")
        assertFalse(cancel.contains("onConfirm()"))
        val confirm = dialog.after("R.string.player_frame_thermal_confirm_accept").before("container.addView(buttons)")
        assertTrue(confirm.contains("dismissWithAnimation(dialog, container) { onConfirm() }"))
        assertFalse(dialog.contains("putBoolean("))
    }

    @Test
    fun `high version local service, surface handover, deferred output surface, and bootstrap race guards remain intact`() {
        val installer = SourceContract.read("$dir/FrameInterpolationFeatureInstaller.kt")
        val install = installer.after("override fun install(environment: HookEnvironment)").before("private fun installAudio(")
        assertTrue(installer.contains("\"tv.danmaku.videoplayer.coreV2.MediaPlayContextImpl\""))
        assertTrue(install.contains("if (adapter == null && !playerProcess) return skipped(environment, \"missing-adapter\")"))
        assertTrue(install.contains("KavaMemberLookup.classOrNull(loader, MEDIA_PLAY_CONTEXT)"))
        assertTrue(install.contains("setDisplayForSurfaceHandover"))
        assertTrue(install.contains("val client = KavaMemberLookup.classOrNull(loader, CLIENT)"))
        assertTrue(install.contains("listOf(\"setOutputSurface\", \"_setOutputSurface\")"))
        assertTrue(install.contains("localClientSurfaces.bind(owner, surface, true)"))
        assertTrue(install.contains("localClientSurfacesActive()"))
        assertTrue(install.contains("deferredSurface[codec] = deferred"))
        assertTrue(install.contains("finishDeferredSurfaceBind(codec, deferred, surface, apk)"))

        val audio = installer.after("private fun installAudio(").before("private fun installAudioClock(")
        assertTrue(audio.contains("audio.ctor7"))
        assertTrue(audio.contains("audio.write.short"))
        assertTrue(audio.contains("audio.write.float4"))
        assertTrue(audio.contains("audio.write.buffer"))

        val activation = installer.after("private fun prepareActivation(").before("private val bridgeHost")
        assertTrue(activation.contains("shouldDeferRoutePublish(provider, verifying, FrameInterpolationProviderBridge.isBootstrapSettled())"))
        val bridgeHost = installer.after("private val bridgeHost =").before("private fun clockProbeEnabled()")
        assertTrue(bridgeHost.contains("override fun allowVsyncDisplayLimit(): Boolean = !playerProcess"))
        assertTrue(bridgeHost.contains("resolveAudioEvidence("))

        val provider = SourceContract.read("$dir/FrameRifePluginProvider.kt")
        val providerBridge = provider.after("internal object FrameInterpolationProviderBridge").before("internal object FrameRouteSelectionCoordinator")
        assertTrue(providerBridge.contains("private var bootstrapSettled = false"))
        assertTrue(providerBridge.contains("fun isBootstrapSettled(): Boolean"))
        assertTrue(providerBridge.contains("fun markBootstrapSettled()"))
        assertTrue(providerBridge.after("fun reset()").contains("bootstrapSettled = false"))
        val prepareQcom = provider.after("private fun prepareQcomBackend(")
            .before("private inner class TrackingPluginFrameQcomFactory(")
        assertFalse(
            "prepareQcomBackend must defer markNativeLoaded until actual native invocation succeeds",
            prepareQcom.contains("materializer.markNativeLoaded(")
        )
        assertTrue(
            "QCOM factory lookup must precede wrapping in TrackingPluginFrameQcomFactory",
            prepareQcom.indexOf("KavaMemberLookup.classOrNull(qcomLoader, QCOM_FACTORY_CLASS)") in
                0 until prepareQcom.indexOf("TrackingPluginFrameQcomFactory(")
        )
        val trackingQcom = provider.after("private inner class TrackingPluginFrameQcomFactory(")
            .before("override fun prepareRifeFactory(")
        assertTrue(
            "TrackingPluginFrameQcomFactory must record native libs via materializer.markNativeLoaded",
            trackingQcom.contains("materializer.markNativeLoaded(")
        )
        val gpuProbeDelegate = trackingQcom.after("override fun probeGpuCapabilities(): Long")
            .before("override fun isQcomAvailable(): Boolean")
        assertTrue(
            "probeGpuCapabilities must mark FRAME_WINDOW_SO_NAME only after delegate returns",
            gpuProbeDelegate.indexOf("delegate.probeGpuCapabilities()") in
                0 until gpuProbeDelegate.indexOf("markSoLoadedOnce(FRAME_WINDOW_SO_NAME")
        )
        val qcomAvailDelegate = trackingQcom.after("override fun isQcomAvailable(): Boolean")
            .before("override fun openQcomWindow(")
        assertTrue(
            "isQcomAvailable must mark QCOM_SO_NAME only after delegate returns true",
            qcomAvailDelegate.indexOf("delegate.isQcomAvailable()") in
                0 until qcomAvailDelegate.indexOf("markSoLoadedOnce(QCOM_SO_NAME")
        )
        val prepareRife = provider.after("private fun prepareRifeBackend(").before("companion object")
        assertTrue(
            "RIFE factory instantiation must succeed before marking native libs loaded",
            prepareRife.indexOf("onPrepareLoaded?.invoke(materialized, createdLoader)") in
                0 until prepareRife.indexOf("materializer.markNativeLoaded(")
        )

        val qcom = SourceContract.read("$dir/FrameQcomBridge.kt")
        assertTrue(qcom.after("private fun openBackend(").before("override fun onFlush()").contains("QCOM_PLUGIN_NOT_READY_MESSAGE"))
    }

    @Test
    fun `auto hdr only stays isolated from interpolation and reuses shared decoder race policy`() {
        val installer = SourceContract.read("$dir/FrameInterpolationFeatureInstaller.kt")
        assertTrue(installer.contains("const val HDR_ID = \"player_auto_hdr\""))
        assertTrue(installer.contains("private val hdrConfig: VisualHdrConfig = VisualHdrConfig.DISABLED"))
        assertTrue(installer.contains("private val anyVisualEnabled: Boolean get() = enabled || srConfig.enabled || hdrConfig.enabled"))

        val install = installer.after("override fun install(environment: HookEnvironment)")
        assertTrue(install.contains("if (hdrConfig.enabled && !hdrActiveAtInstall)"))
        assertTrue(install.contains("environment.capabilityEvidence?.invoke(HDR_ID, FeatureInstallResult.Skipped(\"not-applicable-host\"))"))
        assertTrue(install.contains("complete = srComplete && hdrHooksComplete"))
        assertTrue(install.contains("if (interpolationRequested) {"))
        assertTrue(installer.after("private fun showStatus(status: FrameStatus)").contains("if (!interpolationRequested) return"))

        val hdrHooks = installer.after("private fun installHdrRenderLayerHooks(")
        assertTrue(hdrHooks.contains("PlayerCodecForcePolicy.IJK_OPT_CATEGORY_PLAYER"))
        assertTrue(hdrHooks.contains("PlayerCodecForcePolicy.rewriteDecoderRaceOffBundle("))
        assertTrue(hdrHooks.contains("PlayerCodecForcePolicy.rewriteDecoderRaceOptionArg("))
        assertTrue(hdrHooks.contains("PlayerCodecForcePolicy.OPT_HDR_VIDEO_TYPE"))

        val codecPolicy = SourceContract.read("hook/feature/PlayerCodecForcePolicy.kt")
        assertTrue(codecPolicy.contains("\"enable-decoder-race\""))
        assertTrue(codecPolicy.contains("\"enable_decoder_race\""))
        assertTrue(codecPolicy.contains("val DECODER_RACE_KEYS"))

        val routes = SourceContract.read("$dir/FramePlaybackRoutes.kt")
        val attach = routes.after("fun attach(").before("fun rifeCanAdvance(")
        assertTrue(attach.contains("val hdrDisplaySupported = hdrConfig.enabled && displaySupportsHdrProvider()"))
        assertTrue(attach.contains("hasBackingSurfaceTexture = backingSt != null"))
        assertTrue(attach.contains("isExternalRenderSurface = externalRender"))
        assertTrue(attach.contains("rife_rgb_unsupported"))
        assertTrue(attach.contains("hdr.skipped"))

        // Subsequent playback stability, forced AHB single-period budget, and QCOM cadence/PBO resilience guards.
        assertTrue(installer.contains("listOf(\"reset\", \"syncReset\")"))
        assertTrue(installer.contains("listOf(\"reset\", \"_reset\")"))
        assertTrue(installer.contains("if (playerProcess) mainSurfaces.bind(owner, surface, true)"))
        assertTrue(installer.contains("else localClientSurfaces.bind(owner, surface, true)"))
        assertTrue(installer.contains("surfaceValid = Surface::isValid"))
        assertTrue(installer.contains("probeVerified = !probeResult.capabilities.transientQcomLibraryMiss"))

        val qcom = SourceContract.read("$dir/FrameQcomBridge.kt")
        assertTrue(qcom.contains("fun checkZeroMidpointStartup()"))
        assertTrue(qcom.contains("midpoint_zero_startup"))
        assertTrue(qcom.contains("normalizeObservedCadence("))
        assertTrue(qcom.contains("activeRetirements"))
        val captureBeforeRebuild = qcom.after("private fun capture(").before("rebuildQcomWarpInPlace()")
        assertFalse(
            "capture() must not hoist val backend = checkNotNull(warp) before rebuildQcomWarpInPlace()",
            captureBeforeRebuild.contains("val backend = checkNotNull(warp)")
        )
        assertTrue(qcom.contains("registerActiveRetirement()"))
        assertTrue(qcom.contains("requestedTargetFps ?: host.maxFps()"))

        val publishRoutesBody = installer.after("fun publishRoutes(").before("fun scheduleProviderRefresh(")
        assertTrue(
            "publishRoutes must reuse live engine holder when provider and routeStrategy are unchanged",
            publishRoutesBody.contains("previous.value.strategy == routeStrategy")
        )

        val ahbBackend = SourceContract.read("$dir/FrameRifeAhbBackend.kt")
        assertTrue(ahbBackend.contains("pendingDiscardTask?.cancel(false)"))

        val rifeCanAdvance = routes.after("fun rifeCanAdvance(").before("companion object")
        assertTrue(rifeCanAdvance.contains("if (rifeHolder.isRetired()) return false"))

        val pluginRifeFactory = SourceContract.readRepoFile(
            "plugins/frame-rife/src/main/kotlin/com/bilab/plugin/frame/rife/FrameRifePluginFactory.kt"
        )
        val openAhb = pluginRifeFactory.after("override fun openAhbWindow(").before("val targetFrameNanos")
        assertFalse(
            "Forced AHB window qualification must stay bounded by 1 source period instead of 120ms",
            openAhb.contains("TimeUnit.MILLISECONDS.toNanos(120)")
        )
    }
}
