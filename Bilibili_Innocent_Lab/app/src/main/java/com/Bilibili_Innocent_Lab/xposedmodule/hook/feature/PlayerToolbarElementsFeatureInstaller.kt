package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 竖屏/半屏视频播放器顶部栏（含暂停态）组件屏蔽安装器。
 *
 * 在 `Toolbar*Repository` 构造完成后写入模块专属抑制键 [PlayerToolbarControlTargets.SUPPRESS_TOKEN]：
 * - 同时覆盖 `theseus`（View）与 `theseus2`（Compose）两代顶栏家族，自动涵盖普通视频、番剧/OGV、课程与播单；
 * - 由宿主自身的响应式 `StateFlow<Boolean>` 抑制状态驱动显隐，暂停/恢复、重绑、旋转均零闪烁持续生效；
 * - 宿主增删自身的抑制键（如 `listenModeSuppressor`、`ToolbarCastScreenRepository.unsupported`）不会清除本键；
 * - 保留返回按钮（`<`）、更多菜单（`⋮`）、播放/暂停、进度条与全屏按钮，相应功能仍可从更多菜单进入。
 */
internal class PlayerToolbarElementsFeatureInstaller(
    private val enabled: Boolean,
    private val selected: Set<PlayerToolbarElement>
) : FeatureInstaller {
    override val id: String = ID
    override val capabilityIds: List<String>
        get() = if (enabled) selected.map { it.capabilityId } else emptyList()

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled || selected.isEmpty()) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != HOST) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val loader = environment.classLoader ?: return FeatureInstallResult.Skipped("missing-class-loader")

        val specByBase = HashMap<Class<*>, PlayerToolbarControlTargets.SuppressorSpec?>()
        val installedElements = LinkedHashSet<PlayerToolbarElement>()
        var hooks = 0

        selected.forEach { element ->
            val candidates = PlayerToolbarControlTargets.TARGET_CLASSES[element].orEmpty()
            var elementHooks = 0
            candidates.forEachIndexed { classIndex, className ->
                val repoClass = KavaMemberLookup.classOrNull(loader, className) ?: return@forEachIndexed
                val baseClass = repoClass.superclass ?: return@forEachIndexed
                val spec = specByBase.getOrPut(baseClass) {
                    PlayerToolbarControlTargets.resolveSuppressorBase(repoClass)
                } ?: return@forEachIndexed
                val ctors = KavaMemberLookup.declaredConstructors(repoClass, makeAccessible = true) {
                    !it.isSynthetic && !Modifier.isPrivate(it.modifiers)
                }
                val loggedFailure = AtomicBoolean(false)
                ctors.forEachIndexed { ctorIndex, ctor ->
                    runCatching {
                        environment.registrar.constructor("$ID.${element.id}.$classIndex.$ctorIndex", ctor) {
                            after {
                                if (hasThrowable) return@after
                                val self = instance ?: return@after
                                when (PlayerToolbarControlTargets.applySuppression(self, spec)) {
                                    PlayerToolbarControlTargets.SuppressOutcome.SUPPRESSED -> {
                                        environment.reportRuntimeEvidence(element.capabilityId, FeatureRuntimeStage.OBSERVED)
                                        environment.reportRuntimeEvidence(element.capabilityId, FeatureRuntimeStage.APPLIED, 1)
                                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED, 1)
                                    }
                                    PlayerToolbarControlTargets.SuppressOutcome.ALREADY_SUPPRESSED -> Unit
                                    PlayerToolbarControlTargets.SuppressOutcome.UNSUPPORTED,
                                    PlayerToolbarControlTargets.SuppressOutcome.ERROR -> {
                                        environment.reportRuntimeEvidence(element.capabilityId, FeatureRuntimeStage.ERROR)
                                        if (loggedFailure.compareAndSet(false, true)) {
                                            environment.logError(
                                                "${ID}_${element.id}_apply",
                                                "[BIL] 播放器顶栏组件抑制未生效(${repoClass.name})"
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        hooks++
                        elementHooks++
                    }.onFailure { throwable ->
                        environment.logError(
                            "${ID}_${element.id}_${classIndex}_$ctorIndex",
                            "[BIL] 播放器顶栏组件屏蔽 Hook 注册失败($className): $throwable"
                        )
                    }
                }
            }
            if (elementHooks > 0) installedElements += element
        }

        reportAll(environment, installedElements)
        if (hooks == 0) {
            environment.reportStatus(CHANNEL_STATUS, "missing-player-toolbar-elements")
            return FeatureInstallResult.Skipped("missing-player-toolbar-elements")
        }
        val complete = installedElements.size == selected.size
        environment.reportStatus(
            CHANNEL_STATUS,
            if (complete) "success" else "partial:${installedElements.size}/${selected.size}"
        )
        return FeatureInstallResult.Installed(hooks, complete = complete)
    }

    private fun reportAll(environment: HookEnvironment, installed: Set<PlayerToolbarElement>) {
        for (element in selected) {
            val ready = element in installed
            environment.reportCapabilityCoverage(element.capabilityId, true, if (ready) 1 else 0, 1)
            if (ready) {
                environment.reportRuntimeEvidence(element.capabilityId, FeatureRuntimeStage.ADAPTED)
            }
        }
    }

    companion object {
        const val ID = "player_toolbar_elements"
        private const val HOST = "tv.danmaku.bili"
        private const val CHANNEL_STATUS = "player_toolbar_elements_status"
    }
}
