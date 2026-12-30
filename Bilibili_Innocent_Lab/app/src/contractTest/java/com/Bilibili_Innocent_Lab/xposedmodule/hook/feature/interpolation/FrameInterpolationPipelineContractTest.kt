// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 插帧流水线运行期护栏：
 * - 重复设置输出 Surface 的引用传递、撤销代次防回写、时钟拒绝与锁存时间戳顺序；
 * - GL 稳态读写复用已链接句柄与独占顶点视图，不留共享可变 FloatBuffer；
 * - 准备阶段租约复用、模型读取校验、能力探测失败回退与设备丢失退役接线。
 */
class FrameInterpolationPipelineContractTest {

    private fun read(name: String) = SourceContract.read("hook/feature/interpolation/$name")

    @Test
    fun `capture timing, revocation guards, and clock observation order remain intact`() {
        val installer = read("FrameInterpolationFeatureInstaller.kt")
        val hook = installer.after("hook(\"output.surface\")").before("hook(\"flush\")")
        val before = hook.after("before {").before("after {")
        assertTrue(before.contains("decoderGeneration.commit(codec, decoder.ticket)"))
        assertTrue(before.contains("bridge.decoderInputFor(requested) ?: return@commit"))
        assertTrue(before.contains("args[0] = input"))
        assertFalse(before.contains("result ="))
        val after = hook.after("after {")
        assertTrue(after.contains("borrowed == null && !hasThrowable"))
        assertTrue(after.after("finally {").contains("borrowed?.finishDecoderInput()"))
        val published = installer.after("is FramePlaybackRoutes.Result.Attached ->").before("FramePlaybackRoutes.Result.WaitForRife")
        val registered = published.indexOf("bridges[codec] = outcome.bridge")
        assertTrue(registered >= 0 && published.indexOf("outcome.bridge.onPublished()") > registered)

        val bridge = read("FrameCaptureBridge.kt")
        val restore = bridge.after("private fun onNativeRestored(").before("companion object")
        val guard = restore.indexOf("if (closed.get() || !isCurrent())")
        val switch = restore.indexOf("decoder.setOutputSurface(display)")
        assertTrue(guard >= 0 && switch > guard)
        val close = bridge.after("fun close()").before("private fun onFrame(")
        assertTrue(close.contains("if (isCurrent()) host.setAudioDelayUs(0L)"))
        assertTrue(installer.contains("isCurrent = ticket::isActive"))
        assertTrue(installer.contains("pending.await(codec, decoder, { canAttempt(decoder) }"))
        val change = installer.after("private fun changeOutput(").before("private fun reattach(")
        assertTrue(change.contains("decoderGeneration.commit(codec, ticket)"))
        assertTrue(change.indexOf("externalChanges != 0") in 0 until change.indexOf("codec.setOutputSurface(surface)"))

        val rejection = bridge.after("if (state == FrameTimeline.ClockState.RESTART_REQUIRED").before("clock.reset()")
        assertTrue(
            "repeated invalid snapshots cannot bypass fallback by starting another epoch",
            rejection.contains("if (!session.onClockRejected(now)) return")
        )

        // 通知时刻只能经 FrameArrivalStamp 使用；锁存时刻必须在可能阻塞的 updateTexImage 之后测得。
        val callback = read("FrameGlCapture.kt").after("private fun onFrameAvailable(").before("private fun read(")
        val latch = callback.indexOf("runCatching { texture.updateTexImage() }")
        val observation = callback.indexOf("val latched = System.nanoTime()")
        val delivery = callback.indexOf("listener.onFrame(timestamp, stamp.arrival(timestamp, notifiedNs, latched))")
        assertTrue("latch time is measured after the potentially blocking latch", latch >= 0 && observation > latch)
        assertTrue("notification time is only used through FrameArrivalStamp", delivery > observation)
        assertFalse("raw notification time must not reach the clock", callback.contains("listener.onFrame(timestamp, notifiedNs"))
    }

    @Test
    fun `gl steady-state capture and presenter paths reuse cached handles and owned views`() {
        val capture = read("FrameGlCapture.kt")
        val readPath = capture.after("private fun read(").before("private fun tearDown(")
        assertFalse("steady-state read must not query program handles", readPath.contains("glGetUniformLocation") || readPath.contains("glGetAttribLocation"))
        assertTrue(readPath.contains("handles.uniform(program, UNIFORM_TRANSFORM)"))
        assertTrue(readPath.contains("handles.uniform(program, UNIFORM_OFFSET)"))
        assertTrue(readPath.contains("handles.bindQuad(program)"))
        val captureLink = capture.after("private fun setUp(").before("private fun onFrameAvailable(")
        assertTrue(
            "handles are resolved right after a successful link",
            captureLink.indexOf("handles.link(program)") > captureLink.indexOf("program = FrameGl.program(")
        )
        assertTrue(
            "context teardown drops the cached handles",
            capture.after("private fun tearDown(").before("private companion object").contains("handles.invalidate()")
        )

        val presenter = read("FrameGlPresenter.kt")
        val draw = presenter.after("private fun draw(").before("private var lastTimestampNs = 0L")
        assertFalse("no per-draw size array", draw.contains("IntArray("))
        assertFalse("no per-draw quad views", draw.contains("duplicate(") || draw.contains("glGetAttribLocation"))
        val refresh = draw.lines().single { it.contains("surfaceSize.refresh(windowExtent)") }
        assertFalse(
            "without a reliable resize notification the query must stay unconditional (see FrameGlSurfaceSize)",
            refresh.contains("if ") || refresh.contains("?.")
        )
        assertTrue(draw.contains("handles.bindQuad(rgbProgram)"))
        assertTrue(
            "the surface is still queried through eglQuerySurface",
            presenter.after("private val windowExtent").before("@Volatile private var running").contains("EGL14.eglQuerySurface(")
        )
        val presenterLink = presenter.after("private fun setUp()").before("private fun upload(")
        assertTrue(presenterLink.indexOf("handles.link(rgbProgram)") > presenterLink.indexOf("rgbProgram = FrameGl.program("))
        assertTrue(presenter.after("private fun tearDown()").before("private companion object").contains("handles.invalidate()"))

        val frameGl = read("FrameGl.kt")
        assertFalse(
            "a process-wide FloatBuffer would let GL threads move each other's position",
            frameGl.contains("FLIPPED_QUAD") || frameGl.contains("duplicate(")
        )
        assertFalse(frameGl.contains("fun bindQuad("))
        assertFalse(
            "location queries live only in the FrameGlApi adapter",
            frameGl.before("internal object FrameGlEs2").contains("glGetAttribLocation")
        )

        val handles = read("FrameGlHandles.kt")
        val views = handles.after("internal class FrameGlQuadViews").before("internal class FrameGlProgramHandles")
        assertTrue(views.contains("allocateDirect(") && views.contains("duplicate()"))
        val bind = handles.after("fun bindQuad(").before("private companion object")
        assertFalse(bind.contains("duplicate(") || bind.contains("allocate") || bind.contains("FloatArray(") || bind.contains("IntArray("))
        assertTrue(
            "every renderer owns an instance",
            capture.contains("private val handles = FrameGlProgramHandles(") &&
                presenter.contains("private val handles = FrameGlProgramHandles(")
        )
    }

    @Test
    fun `preparation scratch arena, model verification, capability probe, and device-loss recovery hold`() {
        val holder = read("FrameInterpolationEngineHolder.kt")
        assertFalse(holder.contains("ByteBuffer.allocateDirect("))
        assertFalse(holder.contains("fun medianMs("))
        assertTrue(holder.contains("withScratch(WARM_SIZES + capabilitySizes)"))
        assertTrue(holder.contains("FrameCapabilityProbe(arena)"))
        assertTrue(holder.contains("withScratch(listOf(size), inputs = 2)"))

        val queued = holder.after("fun prewarm(width:").before("private fun warm(")
        assertTrue(queued.contains("engine.claimWarmup(size)"))
        assertTrue(queued.contains("backend === engine && ready()"))
        assertTrue(queued.after("finally {").contains("engine.finishWarmup(size, status)"))
        assertTrue(queued.contains("engine.finishWarmup(size, FrameInterpolationBackend.Status.BUSY)"))
        val warm = holder.after("private fun warm(").before("private fun robustMs(")
        assertTrue(warm.contains("if (status != FrameInterpolationBackend.Status.OK) retireLostDevice(engine)"))

        val loadFn = holder.after("private fun load()").before("private fun probeFp16Pipeline(")
        val probeIdx = loadFn.indexOf("probeFp16Pipeline(fp16Engine)")
        val modelOnlyIdx = loadFn.indexOf("if (modelOnly)")
        assertTrue("FP16 inference probe must run before modelOnly early return", probeIdx in 0 until modelOnlyIdx)
        val closeIdx = loadFn.indexOf("fp16Engine.close()")
        val fallbackIdx = loadFn.indexOf("if (probeStatus in FP16_FALLBACK_STATUSES)")
        val lostIdx = loadFn.indexOf("if (lost)")
        assertTrue("deviceLost must be handled before FP16 fallback", lostIdx in 0 until fallbackIdx)
        assertTrue("FP16 engine must close before retrying FP32", closeIdx in 0 until fallbackIdx)
        assertTrue(loadFn.contains("fp16Disabled = true"))

        val fp16Probe = holder.after("private fun probeFp16Pipeline(").before("private fun retireFp16ForCapabilityFallback(")
        assertTrue(fp16Probe.contains("val size = WARM_SIZES.last()"))
        assertTrue(fp16Probe.contains("engine.claimWarmup(size)"))
        assertTrue(fp16Probe.contains("withScratch(listOf(size), inputs = 2)"))
        assertTrue(fp16Probe.contains("OutOfMemoryError") && fp16Probe.contains("ManagedMemoryDomain.ManagedException"))
        assertTrue(fp16Probe.after("finally {").contains("engine.finishWarmup(size, status)"))

        val warmAndMeasure = holder.after("private fun warmAndMeasureCapability(").before("private fun withScratch(")
        assertTrue(
            "capability FP32 reload must execute after withScratch releases managed memory",
            warmAndMeasure.indexOf("if (pendingFp32Reload)") > warmAndMeasure.indexOf("measureCapability(engine, arena)")
        )

        val session = holder.after("private fun withScratch(").before("@Volatile private var modelName")
        assertTrue(session.contains("FrameScratchArena.withMemory(bytes, inputs)"))
        val arena = read("FrameScratchArena.kt")
        val scope = arena.after("fun withMemory(")
        assertTrue(scope.contains("FramePreparationMemory.withStorage("))
        assertTrue(scope.after("finally {").contains("arena.invalidate()"))
        val memory = read("FramePreparationMemory.kt")
        assertTrue(memory.contains("ManagedMemoryDomain.system("))
        assertTrue(memory.contains(".use { allocation ->"))
        assertTrue(memory.contains("allocation.borrowWrite().use { lease ->"))
        assertTrue(memory.contains("lease.withDirectBuffer { storage ->"))

        val backend = read("FrameInterpolationBackend.kt")
        val openBody = backend.after("fun openFromPlugin(").before("internal object FrameInterpolationNative")
        assertTrue(openBody.contains("FramePreparationMemory.withStorage("))
        assertTrue(openBody.contains("factory.open("))
        assertFalse(backend.contains("ByteBuffer.allocateDirect"))

        val measure = holder.after("private fun measureCapability(").before("/** 为宿主实际尺寸预热")
        assertTrue(measure.contains("measured != null && measured.also { chosenMs = it } <="))
        assertTrue(measure.contains("engine.probeInterpolation("))
        val evidence = backend.after("fun probeInterpolation(").before("fun analyzeScene(")
        assertTrue(evidence.contains("engine.probeInterpolation("))
        val pluginRifeFactory = SourceContract.readRepoFile(
            "plugins/frame-rife/src/main/kotlin/com/bilab/plugin/frame/rife/FrameRifePluginFactory.kt"
        )
        assertTrue(pluginRifeFactory.contains("MediaNative.frameLoad(handle, param, weights)"))
        assertTrue(pluginRifeFactory.contains("MediaNative.PRECISION_VULKAN_FP16_STORAGE_FP32_MATH"))
        assertTrue(pluginRifeFactory.contains("MediaNative.frameConfigureEx("))
        assertTrue(pluginRifeFactory.contains("MediaNative.OPT_RIFE_V422_RECOMMENDED"))
        assertTrue(pluginRifeFactory.contains("MediaNative.frameSetOptimizationFlags("))
        assertTrue(pluginRifeFactory.contains("session.modelId()"))
        assertTrue(pluginRifeFactory.contains("catch (_: LinkageError)"))
        assertTrue(pluginRifeFactory.contains("FrameRifeConfigPolicy.isRifeV422LiteModel("))
        assertTrue(pluginRifeFactory.contains("isV422LiteModel = isV422Lite"))
        assertTrue(pluginRifeFactory.contains("if (backendNativeValue != BACKEND_VULKAN || flags == 0 || !isV422LiteModel) return 0"))
        assertTrue(pluginRifeFactory.contains("exResult == STATUS_UNSUPPORTED_BACKEND && decoded.fp16"))
        assertTrue(pluginRifeFactory.contains("fallbackToLegacy || exResult == STATUS_UNSUPPORTED_BACKEND"))
        assertTrue(pluginRifeFactory.contains("catch (err: LinkageError)"))
        assertTrue(pluginRifeFactory.contains("fun closeWithRetirement("))
        val pluginProbe = pluginRifeFactory.after("override fun probeInterpolation(").before("override fun analyzeScene(")
        assertTrue(pluginProbe.contains("if (status != 0) return status"))
        assertTrue(pluginProbe.contains("MediaNative.frameLastFrameKind(handle) == FRAME_INFERRED"))
        assertTrue(pluginProbe.contains("MediaNative.frameLastEffectiveFlowScale(handle) == flowScale"))
        val robust = holder.after("private fun robustMs(").before("@Synchronized private fun fail(")
        assertTrue(robust.contains("is FrameCapabilityProbe.Result.Failed"))
        assertTrue(robust.contains("engine.capability.failed"))
        assertTrue(robust.contains("null"))

        val probe = read("FrameCapabilityProbe.kt")
        assertTrue(probe.contains("val warm = step(0)"))
        assertTrue(probe.contains("if (warm != FrameInterpolationBackend.Status.OK) return Result.Failed(warm, 0)"))
        assertTrue(probe.contains("if (status != FrameInterpolationBackend.Status.OK) return Result.Failed(status, index + 1)"))
        assertTrue(probe.contains("Result.Measured(times[1], times)"))
        assertTrue(probe.before("val started = nanoTime()").contains("arena.input(it, bytes)"))

        assertTrue(backend.contains("engine.deviceLost()"))
        assertTrue(pluginRifeFactory.contains("MediaNative.frameDeviceLossStatus(handle) == MGC_DEVICE_LOST"))
        val retire = holder.after("private fun retireLostDevice(").before("@Synchronized private fun fail(")
        assertTrue(retire.before("backend = null").contains("if (backend !== engine || !engine.deviceLost()) return false"))
        assertTrue(retire.contains("engine.close()"))
        assertTrue(retire.after("finally {").contains("fail(\"device-lost\", FramePreparationRetry.Work.LOAD)"))

        val arenaCode = arena.after("internal class FrameScratchArena(")
        assertFalse(arenaCode.contains("FrameBufferLedger."))
        assertFalse(arenaCode.contains("ByteBuffer.allocateDirect"))
        assertTrue(arenaCode.contains("slot.asReadOnlyBuffer()"))
    }

    @Test
    fun `gl cleanup, vsync grid synchronization, and engine hot-path guards remain intact`() {
        val frameGl = read("FrameGl.kt")
        val programFn = frameGl.after("fun program(").before("private const val CONTEXT_PRIORITY_LEVEL_IMG")
        assertTrue(programFn.contains("GLES20.glDeleteShader("))
        assertTrue(programFn.contains("GLES20.glDeleteProgram(program)"))

        val capture = read("FrameGlCapture.kt")
        assertTrue(capture.contains("private var fboTexture = 0"))
        val captureTear = capture.after("private fun tearDown(").before("private companion object")
        assertTrue(captureTear.contains("GLES20.glDeleteFramebuffers("))
        assertTrue(captureTear.contains("GLES20.glDeleteTextures("))
        assertTrue(captureTear.contains("GLES20.glDeleteProgram(program)"))

        val presenter = read("FrameGlPresenter.kt")
        val deliver = presenter.after("private fun deliver(").before("private fun settlePending(")
        assertTrue(deliver.indexOf("synchronized(lock)") in 0 until deliver.indexOf("vsync.sameRefresh("))
        val presenterTear = presenter.after("private fun tearDown()").before("private companion object")
        assertTrue(presenterTear.contains("GLES20.glDeleteTextures("))
        assertTrue(presenterTear.contains("GLES20.glDeleteProgram(rgbProgram)"))

        val holder = read("FrameInterpolationEngineHolder.kt")
        val processFrame = holder.after("private fun processFrame(").before("override fun close()")
        val firstPatched = processFrame.indexOf("engine.patchedTiles()")
        assertTrue(firstPatched >= 0 && firstPatched == processFrame.lastIndexOf("engine.patchedTiles()"))
        val dump = holder.after("private fun maybeDump(").before("fun worker():")
        assertTrue(dump.contains("DUMP_PROBE_INTERVAL_NS"))

        // Display mode state and EGL teardown must tolerate multi-display transitions and lost contexts.
        val installer = read("FrameInterpolationFeatureInstaller.kt")
        assertTrue(installer.contains("Collections.synchronizedMap(WeakHashMap<Activity, DisplayRequestBaseline>())"))
        assertTrue(installer.contains("Collections.synchronizedMap(WeakHashMap<Activity, AutoCloseable>())"))
        val pauseHook = installer.after("hook(\"display.pause\")").before("if (adapter != null)")
        assertTrue(pauseHook.contains("if (activity.isDestroyed) return@after"))
        assertTrue(pauseHook.contains("window.peekDecorView()"))
        assertFalse(pauseHook.contains("window.decorView"))
        assertTrue(installer.contains("DisplayRequestPolicy.planResume("))
        assertTrue(installer.contains("DisplayRequestPolicy.planPause("))
        assertTrue(installer.contains("recordObservedDisplayMode("))
        assertTrue(installer.contains("refreshTrackedWindowsOnDisplayChange()"))

        val ahbClose = read("FrameAhbProbeSurface.kt").after("override fun close()")
        assertFalse(ahbClose.contains("check("))
        val pluginAhbClose = SourceContract.readRepoFile(
            "plugins/frame-rife/src/main/kotlin/com/bilab/plugin/frame/rife/FrameAhbProbeSurface.kt"
        ).after("override fun close()")
        assertFalse(pluginAhbClose.contains("check("))
        assertTrue(pluginAhbClose.contains("EGL14.EGL_NO_DISPLAY") && pluginAhbClose.contains("finally {"))
        val pluginRifeFactory = SourceContract.readRepoFile(
            "plugins/frame-rife/src/main/kotlin/com/bilab/plugin/frame/rife/FrameRifePluginFactory.kt"
        )
        val pluginOpenAhb = pluginRifeFactory.after("override fun openAhbWindow(").before("override fun unreliablePermille(")
        val tryIdx = pluginOpenAhb.indexOf("try {\n                fixture.prepare(")
        val finallyIdx = pluginOpenAhb.indexOf("} finally {")
        assertTrue(tryIdx in 0 until finallyIdx)
        val pluginQualify = pluginRifeFactory.after("fun qualify(").before("private fun drain(")
        assertTrue(pluginQualify.contains("LockSupport.parkNanos("))
        assertTrue(pluginQualify.contains("!Thread.currentThread().isInterrupted"))
        assertTrue(pluginQualify.contains("sorted[times.size / 2]"))
        assertFalse(pluginQualify.contains("times.max()"))
        val pluginQcomFactory = SourceContract.readRepoFile(
            "plugins/frame-rife/src/main/kotlin/com/bilab/plugin/frame/rife/FrameQcomPluginFactory.kt"
        )
        assertTrue(pluginQcomFactory.contains("findLibrary(\"bil_frame_window\")"))
        val ensureQcomLoaded = pluginQcomFactory
            .after("private fun ensureQcomMotionLoaded(): Boolean {")
            .before("internal fun loadQcomMotionWithPreload(")
        assertTrue(ensureQcomLoaded.contains("loadQcomMotionWithPreload("))
        assertTrue(
            "QCOM motion library preload must be configured ahead of Class.forName(QcomMotionNative)",
            ensureQcomLoaded.indexOf("loadAbsolutePath = { path -> System.load(path) }") in
                0 until ensureQcomLoaded.indexOf("Class.forName(")
        )
        val preloadHelper = pluginQcomFactory.after("internal fun loadQcomMotionWithPreload(")
        assertTrue(
            "Preload must attempt System.load before invoking QcomMotionNative.<clinit>/ensureLoaded",
            preloadHelper.indexOf("loadAbsolutePath(preloadedPath)") in
                0 until preloadHelper.indexOf("invokeEnsureLoaded()")
        )

        val frameWindowCpp = SourceContract.readRepoFile(
            "plugins/frame-rife/src/main/cpp/frame_window.cpp"
        )
        assertTrue(frameWindowCpp.contains("pthread_mutex_t gVulkanMutex = PTHREAD_MUTEX_INITIALIZER;"))
        assertFalse(
            "libvulkan dlopen must stay mutex-guarded and retryable rather than latched by pthread_once",
            frameWindowCpp.contains("pthread_once(") || frameWindowCpp.contains("pthread_once_t")
        )
        val cppProbe = frameWindowCpp.after(
            "Java_com_bilab_plugin_frame_rife_FrameWindowGeometryNative_probeGpuCapabilities("
        )
        assertTrue(cppProbe.contains("MutexGuard lock(&gVulkanMutex);"))
        assertTrue(cppProbe.contains("VK_INCOMPLETE"))
        assertTrue(
            cppProbe.contains("if (bestPacked != 0) {") &&
                cppProbe.contains("gHasCachedGpuCapabilities = true;")
        )
        assertFalse(
            "Failed Vulkan physical-device enumeration must return 0 rather than bare kFlagVulkanAvailable",
            cppProbe.contains("return kFlagVulkanAvailable;")
        )

        val windowGeometry = read("FrameWindowGeometry.kt")
        val detailedWindow = windowGeometry
            .after("fun rawGpuCapabilitiesDetailed(")
            .before("fun rawGpuCapabilitiesOrNull(")
        assertFalse(
            "rawGpuCapabilitiesDetailed must stay bound to the locked provider parameter instead of global bridge state",
            detailedWindow.contains("FrameInterpolationProviderBridge")
        )

        val gpuProbe = read("FrameGpuCapabilityProbe.kt")
        assertTrue(gpuProbe.contains("rawGpuCapabilitiesDetailed(provider, runtimeAbi)"))
        val failedBranch = gpuProbe
            .after("is RawGpuProbeOutcome.Failed -> {")
            .before("is RawGpuProbeOutcome.Value -> {")
        assertFalse(
            "Transient probe failures must never populate negative cache",
            failedBranch.contains("cacheTerminalResultLocked(") || failedBranch.contains("cachedResult =")
        )
        val incompleteBranch = gpuProbe
            .after("if (incompleteEnumeration) {")
            .before("if (!vulkanCompute) {")
        assertTrue(incompleteBranch.contains("TRANSIENT_RETRY_BACKOFF_MS"))
        assertTrue(incompleteBranch.contains("FrameGpuProbeResult.TransientFailure("))
        assertFalse(
            "Bare 1L / 0L incomplete Vulkan enumerations must never populate negative cache",
            incompleteBranch.contains("cacheTerminalResultLocked(") || incompleteBranch.contains("cachedResult =")
        )
        val qcomDisconnect = read("FrameQcomEgl.kt").after("fun disconnect()").before("fun close()")
        assertFalse(qcomDisconnect.contains("check("))
        assertTrue(qcomDisconnect.contains("owner.isValid"))
        val qcomClose = read("FrameQcomEgl.kt").after("fun close()").before("internal class PresentationTimeTracker")
        assertTrue(qcomClose.contains("try {") && qcomClose.contains("finally {"))
        assertTrue(presenterTear.contains("target.isValid") && presenterTear.contains("finally {"))

        val audioRescue = SourceContract.read("hook/feature/audio/AudioRescueFeatureInstaller.kt")
        val audioBefore = audioRescue.after("before {").before("after {")
        assertTrue(audioBefore.indexOf("val pending = try {") in 0 until audioBefore.indexOf("session.reset()"))
        assertTrue(audioBefore.indexOf("session.reset()") in 0 until audioBefore.indexOf("session.faulted = true"))
        assertTrue(audioRescue.contains("Session.create("))
    }
}
