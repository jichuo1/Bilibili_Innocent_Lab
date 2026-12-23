// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.interaction

import com.Bilibili_Innocent_Lab.xposedmodule.contract.KotlinSourceScanner
import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.afterLast
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.SettingsUiSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 宿主侧弹性交互装配与排除边界护栏：
 * - 可展开标题与「模块已激活」整卡参与全局长按弹性，并保持自绘圆角涟漪轮廓；
 * - 只有角标（不独占图标手势）保留 `EXCLUDED_TAG`；卡片内的分段 scrub 条采用 LCE 1.6.5 `COOPERATIVE_TAG` 协作弹性并接入逐帧 `onVisualMovement`；
 * - `SkinnedActivity` 为主窗口与弹窗控制器统一设置 `PARENT_BOUNDS` 行程策略。
 */
class ElasticInteractionWiringContractTest {

    private fun headerInitBefore(anchor: String): String =
        SettingsUiSource.settingsPageFiles()
            .map { SourceContract.normalize(it.second) }
            .singleOrNull { it.contains(anchor) }
            .let { requireNotNull(it) { "anchor must appear in exactly one settings file: $anchor" } }
            .before(anchor)
            .afterLast("init = {")

    @Test
    fun expandableHeadersAndActivationCardParticipateWithRoundedSelfRipples() {
        for (anchor in listOf(
            "setOnClickListener { toggleSecondaryMenu(SettingsSearchSection.PURIFICATION_ADVANCED) }",
            "setOnClickListener { toggleSecondaryMenu(SettingsSearchSection.ENHANCEMENT_ADVANCED) }",
            "setOnClickListener { toggleSecondaryMenu(SettingsSearchSection.APPEARANCE) }",
            "setOnClickListener { toggleSecondaryMenu(SettingsSearchSection.COMPATIBILITY) }"
        )) {
            val block = headerInitBefore(anchor)
            assertFalse(anchor, block.contains("EXCLUDED_TAG"))
            assertTrue(anchor, block.contains("background = selfRippleBackground(10f)"))
            assertTrue(anchor, block.contains("isClickable = true"))
        }

        val advancedHeader = SettingsUiSource.function("advancedCategoryScope")
            .after("header = linearLayout(")
            .before("}) {")
        assertFalse(advancedHeader.contains("EXCLUDED_TAG"))
        assertTrue(advancedHeader.contains("foreground = selfRippleBackground(12f)"))
        assertTrue(advancedHeader.contains("setOnClickListener { toggleAdvancedCategory(category) }"))

        val cardInit = SettingsUiSource.function("activationPageCard")
            .after("init = {")
            .before("imageView(")
        assertFalse(cardInit.contains("EXCLUDED_TAG"))
        assertTrue(cardInit.contains("isClickable = true"))
        assertFalse("整卡不能再跳转诊断", cardInit.contains("launchDiagnostics()"))
        assertFalse(cardInit.contains("setOnClickListener"))
        assertTrue(cardInit.contains("selfRippleBackground(ActivationCardVisualSpec.CORNER_RADIUS_DP)"))

        val mainPage = SettingsUiSource.settingsPage()
        assertEquals(1, Regex(Regex.escape("setOnClickListener { launchDiagnostics() }")).findAll(mainPage).count())

        val render = SettingsUiSource.function("renderActivationUi")
            .after("activationCardView?.apply {")
            .before("val activationContentColor")
        assertTrue(render.contains("selfRippleBackground(ActivationCardVisualSpec.CORNER_RADIUS_DP)"))
        assertTrue(render.contains("ActivationCardAccentDrawable(accentColor"))
        assertFalse(render.contains("foreground = if (activated) null"))

        val ripple = SettingsUiSource.function("selfRippleBackground")
        assertTrue(ripple.contains("val content = GradientDrawable()"))
        assertTrue(ripple.contains("val mask = GradientDrawable()"))
        assertFalse(ripple.contains("ColorDrawable(Color.TRANSPARENT)"))
        assertEquals(2, ripple.lines().count { it.trimStart().startsWith("cornerRadius = ") })
        assertTrue(ripple.contains("val darkTheme = ColorUtils.calculateLuminance(monetColors.surface) < 0.5"))
        assertTrue(ripple.contains("ColorUtils.setAlphaComponent(Color.WHITE, LIGHT_THEME_RIPPLE_ALPHA)"))
        assertTrue(ripple.contains("return CoverableRippleDrawable(rippleColor, content, mask)"))

        val diagnostics = SourceContract.read("ui/activity/DiagnosticsActivity.kt")
        val diagnosticsRipple = KotlinSourceScanner.functions(diagnostics, "rippleBackground").single()
        assertFalse(diagnosticsRipple.contains("toDrawable()"))
        assertTrue(diagnosticsRipple.contains("RecipeDrawable.forView(this, contentRecipe)"))
        assertTrue(diagnosticsRipple.contains("RecipeDrawable.forView(this, maskRecipe)"))
        assertTrue(diagnosticsRipple.contains("override fun getOutline(outline: Outline)"))
        for (recipe in listOf("transparent14Recipe", "mask14Recipe", "transparent20Recipe", "mask20Recipe")) {
            assertTrue(
                recipe,
                KotlinSourceScanner.properties(diagnostics, recipe).single()
                    .contains("ShapeSpec.roundRect(Length.dp(")
            )
        }
    }

    @Test
    fun gestureExclusionAndHostTravelPolicyStayScopedToLocalOwners() {
        val mainPage = SettingsUiSource.settingsPage()
        val scope = SourceContract.read("ui/meguviz/SettingsScope.kt")
        assertEquals(1, mainPage.split("EXCLUDED_TAG").size - 1)
        assertEquals(0, scope.split("EXCLUDED_TAG").size - 1)
        assertEquals(1, scope.split("COOPERATIVE_TAG").size - 1)

        val badge = mainPage.after("githubUpdateBadge = this").before("visibility = View.INVISIBLE")
        assertTrue(badge.contains("ElasticInteractionController.EXCLUDED_TAG"))

        val scrub = KotlinSourceScanner.functions(scope, "segmentScrubRow").single()
        assertTrue(scrub.contains("ElasticInteractionController.COOPERATIVE_TAG"))
        assertTrue(scrub.contains("onVisualMovement = {"))
        assertTrue(scrub.contains("notifyPreparedSkinSurfaceTransformChanged("))

        val host = SourceContract.read("ui/skin/activity/SkinnedActivity.kt")
        assertEquals(
            2,
            host.split("travelPolicy = com.lumen.coacervation.engine.interaction.ElasticTravelPolicy.PARENT_BOUNDS").size - 1
        )
        val controllerAlias = SourceContract.read("ui/interaction/ElasticInteractionController.kt")
        assertTrue(
            controllerAlias.contains(
                "typealias ElasticInteractionController = com.lumen.coacervation.engine.interaction.ElasticInteractionController"
            )
        )
    }

    @Test
    fun activityAndDialogUseTheSameElasticTouchInputAdapter() {
        val host = SourceContract.read("ui/skin/activity/SkinnedActivity.kt")
        val activity = host.after("override fun dispatchTouchEvent(").before("protected fun clearElasticInteractions()")
        val dialog = KotlinSourceScanner.functions(host, "installDialogElasticInteraction").single()
        for (dispatch in listOf(activity, dialog)) {
            assertTrue(dispatch.contains("WindowElasticTouchInput(root, controller)"))
            assertTrue(dispatch.contains("input.dispatch(event)"))
        }
    }

    @Test
    fun pluginSettingsKeepTheirOpeningButtonAndUseTheEngineScrollSurface() {
        val ui = SourceContract.read("plugin/ui/PluginManagementDialogController.kt")
        val card = KotlinSourceScanner.functions(ui, "buildPluginCard").single()
        assertTrue(card.contains("openSettingsDialog(host, item, schema, generation, button, dialog, outerContainer)"))
        val open = KotlinSourceScanner.functions(ui, "openSettingsDialog").single()
        assertTrue(open.contains("host.currentActiveDialog() !== parentDialog"))
        assertTrue(open.contains("!anchor.isAttachedToWindow"))
        assertTrue(open.after("DeclarativePluginSettingsRenderer.render(schema, store)")
            .contains("showSettingsDialog(host, item, fields, anchor, parentDialog, cover)"))
        val panel = KotlinSourceScanner.functions(ui, "showSettingsDialog").single()
        assertTrue(panel.contains("anchor = anchor"))
        assertTrue(panel.contains("parentDialog?.takeIf(Dialog::isShowing)"))
        assertTrue(panel.contains("container.addView(scrollSurface"))
        assertTrue(panel.after("val scrollSurface = FrameLayout(activity)").before("container.addView(scrollSurface")
            .contains("background = RecipeDrawable.forView(this, transparent14Recipe)"))

        val modal = SourceContract.read("ui/activity/ModalPresenter.kt")
        val centered = KotlinSourceScanner.functions(modal, "presentCenteredDialog").single()
        assertTrue(centered.contains("ModalCardRoot(activity)"))
        assertTrue(centered.contains("IconAnchoredMotionController("))
        assertTrue(centered.contains("morphController.startEntry()"))
        assertTrue(centered.contains("tryDismissAnchored(dialog, interactive)"))
        assertTrue(centered.contains("LumenPanelScroll.prepare(container)"))
    }

    @Test
    fun modalsSecondaryActivitiesCheckBoxesAndCardsPreserveElasticInteraction() {
        val modalPresenter = SourceContract.read("ui/activity/ModalPresenter.kt")
        val centered = KotlinSourceScanner.functions(modalPresenter, "presentCenteredDialog").single()
        assertTrue(centered.contains("activity.clearPreparedElasticInteractions()"))
        assertTrue(centered.contains("container.tag = ElasticInteractionController.CONTAINER_TAG"))
        assertTrue(centered.contains("protectInsetModalScrollViewport("))
        assertTrue(centered.contains("protectInsetModalScrollViewports(container)"))
        val sized = KotlinSourceScanner.functions(modalPresenter, "presentSizedModalDialog").single()
        assertTrue(sized.contains("ModalPresenter.protectInsetModalScrollViewport(container, target, viewport)"))
        assertTrue(sized.contains("ModalPresenter.protectInsetModalScrollViewports(container)"))

        val skinned = SourceContract.read("ui/skin/activity/SkinnedActivity.kt")
        val pass = KotlinSourceScanner.functions(skinned, "stylePreparedSkinControls").single()
        val checkBoxBranch = pass.after("is CheckBox -> {").before("is EditText ->")
        assertFalse("CheckBox must retain rounded ripple surface", checkBoxBranch.contains("view.background = null"))
        assertTrue(checkBoxBranch.contains("replaceControlBackground(view, skinSelfRippleBackground(10f))"))
        assertTrue(pass.after("is EditText -> {").contains("is android.widget.RadioButton -> {"))
        assertTrue(skinned.contains("fun clearPreparedElasticInteractions()"))
        val passiveHelper = KotlinSourceScanner.functions(skinned, "enablePassiveElasticCard").single()
        assertTrue(passiveHelper.contains("view.foreground = skinSelfRippleBackground(radiusDp)"))
        assertTrue(passiveHelper.contains("view.isClickable = true"))

        for (page in listOf(
            "DiagnosticsActivity",
            "SettingsBackupActivity",
            "PluginManagerActivity",
            "PluginGroupManagementActivity",
            "PluginPermissionCenterActivity",
            "PluginPermissionCategoryActivity",
            "PluginPermissionDetailActivity"
        )) {
            val code = SourceContract.read("ui/activity/$page.kt")
            assertTrue(
                "$page must clear followScreenCorners once settled expanded",
                KotlinSourceScanner.functions(code, "onMotionExpanded").single()
                    .contains("motionHost.followScreenCorners = false")
            )
            assertTrue(
                "$page must re-enable followScreenCorners while morphing",
                KotlinSourceScanner.functions(code, "onMotionStarted").single()
                    .contains("motionHost.followScreenCorners = true")
            )
        }

        val favoritesRender = KotlinSourceScanner.functions(
            SourceContract.read("ui/activity/SettingsHomePresenter.kt"),
            "renderFavorites"
        ).single()
        assertTrue(favoritesRender.contains("card.foreground = activity.selfRippleBackground(18f)"))
        assertTrue(favoritesRender.contains("card.isClickable = true"))

        val freeCopy = SourceContract.read("ui/activity/FreeCopyActivity.kt")
        assertTrue(freeCopy.contains("tag = ElasticInteractionController.CONTAINER_TAG"))
        assertTrue(freeCopy.contains("background = skinSelfRippleBackground(24f)"))

        for (path in listOf(
            "plugin/ui/PluginManagementDialogController.kt",
            "plugin/ui/PluginInstallPreviewDialog.kt"
        )) {
            val code = SourceContract.read(path)
            assertTrue("$path misses clipToPadding = false", code.contains("clipToPadding = false"))
            assertTrue("$path misses enablePassiveElasticCard", code.contains("enablePassiveElasticCard("))
            assertTrue("$path misses rounded RippleDrawable outline", code.contains("override fun getOutline(outline: Outline)"))
        }

        for (page in listOf(
            "PluginManagerActivity",
            "PluginGroupManagementActivity",
            "PluginPermissionCenterActivity",
            "PluginPermissionCategoryActivity",
            "PluginPermissionDetailActivity"
        )) {
            val code = SourceContract.read("ui/activity/$page.kt")
            val toolbar = KotlinSourceScanner.functions(code, "buildToolbar").single()
            assertTrue("$page toolbar must disable clipChildren for elastic back/action buttons", toolbar.contains("clipChildren = false"))
            assertTrue("$page toolbar must disable clipToPadding for elastic back/action buttons", toolbar.contains("clipToPadding = false"))
        }

        val pluginUi = SourceContract.read("plugin/ui/PluginManagementDialogController.kt")
        val quarantine = KotlinSourceScanner.functions(pluginUi, "buildQuarantineSection").single()
        assertTrue("Quarantine accordion must use ExpandingSkinCard", quarantine.contains("ExpandingSkinCard(activity)"))
        assertTrue("Quarantine accordion must configure ExpandingSkinCard via setCardSurface", quarantine.contains("setCardSurface(activity, host.monetColors.surfaceVariant, 15f)"))
        assertTrue("Quarantine accordion must support passive elastic drag and glow", quarantine.contains("enablePassiveElasticCard(this, 15f)"))
        assertTrue("Quarantine accordion must use ic_chevron_down vector", quarantine.contains("R.drawable.ic_chevron_down"))
        val noticeBanner = KotlinSourceScanner.functions(pluginUi, "buildNoticeBanner").single()
        assertTrue("Plugin manager notice banners must support passive elastic drag and glow", noticeBanner.contains("enablePassiveElasticCard(this, 12f)"))
        val declarative = KotlinSourceScanner.functions(pluginUi, "renderDeclarativeControl").single()
        assertTrue("Plugin settings slider must use LumenSlider", declarative.contains("LumenSlider(activity)"))
        assertFalse("Plugin settings slider must not regress to raw SeekBar", declarative.contains("SeekBar(activity)"))

        val groupRows = SourceContract.read("plugin/ui/PluginGroupManagerRows.kt")
        assertTrue("Group accordion must use ExpandingSkinCard", groupRows.contains("ExpandingSkinCard(activity)"))
        assertTrue("Group accordion must configure ExpandingSkinCard via setCardSurface", groupRows.contains("setCardSurface(activity, surfaceColor, cornerRadiusDp)"))
        assertTrue("Group accordion must support passive elastic drag and glow", groupRows.contains("enablePassiveElasticCard(this, cornerRadiusDp)"))
        assertTrue("Group accordion must use ic_chevron_down vector", groupRows.contains("R.drawable.ic_chevron_down"))

        val groupInstall = SourceContract.read("plugin/ui/PluginGroupInstallDialog.kt")
        assertTrue("Group install review cards must disable clipToPadding", groupInstall.contains("clipToPadding = false"))
        assertTrue("Group install review cards must support passive elastic drag and glow", groupInstall.contains("enablePassiveElasticCard(this, 15f)"))

        val previewNotice = KotlinSourceScanner.functions(
            SourceContract.read("plugin/ui/PluginInstallPreviewDialog.kt"),
            "noticeBanner"
        ).single()
        assertTrue("Plugin install preview notice banners must support passive elastic drag and glow", previewNotice.contains("enablePassiveElasticCard(this, 12f)"))

        val permCenter = SourceContract.read("plugin/ui/PluginPermissionCenter.kt")
        assertTrue("Permission center overview must use LCE 1.6.5 LumenInlinePager", permCenter.contains("LumenInlinePager(activity)"))
        assertTrue("Permission center overview must use LumenSegmentScrubBar", permCenter.contains("LumenSegmentScrubBar(activity, null)"))
        assertTrue("Permission center scrub bar must use cooperative elastic tag", permCenter.contains("ElasticInteractionController.COOPERATIVE_TAG"))
        assertTrue("Permission center scrub bar must wire continuous scrub into inline pager",
            permCenter.contains("inlinePager.beginScrub()") &&
                permCenter.contains("inlinePager.scrubTo(") &&
                permCenter.contains("inlinePager.endScrub("))
        assertTrue("Permission center scrub bar must wire transform-only visual movement",
            permCenter.contains("onVisualMovement = { host.notifyPreparedSkinSurfaceTransformChanged(it) }"))
        assertTrue("Permission center inline pages must use LumenPageScrollView", permCenter.contains("LumenPageScrollView(activity"))
        val permNotice = KotlinSourceScanner.functions(permCenter, "addNoticeBanner").single()
        assertTrue("Permission center notice banners must support passive elastic drag and glow", permNotice.contains("enablePassiveElasticCard(this, 12f)"))

        val groupPage = SourceContract.read("plugin/ui/PluginGroupManagementPage.kt")
        assertTrue("Group reorder must use LumenReorderCallback", groupPage.contains("LumenReorderCallback("))
        assertTrue("Group reorder must wire ReorderDepthMotion into LumenReorderCallback", groupPage.contains("ReorderDepthMotion()"))
        assertTrue("Group reorder must implement ReorderMotion hooks", groupPage.contains("object : ReorderMotion"))
        assertEquals(
            "Group reorder must wire transform-only onVisualMovement on both ReorderDepthMotion and LumenReorderCallback",
            2,
            Regex(Regex.escape("onVisualMovement = { host.notifyPreparedSkinSurfaceTransformChanged(it) }")).findAll(groupPage).count()
        )
        assertTrue("Group reorder must dispose LumenReorderCallback in close()", groupPage.contains("reorder.dispose()"))
        assertTrue("Group reorder must cancel depth motion on recycled holders", groupPage.contains("reorderMotion.cancel(holder.itemView)"))
        assertTrue("Group reorder handle must support direct drag start", groupPage.contains("dragHelper.startDrag(this)"))
        assertTrue("Group reorder must fold own members for smooth neighbor yielding", groupPage.contains("foldMembersUnder("))
        assertTrue("Group reorder must align moveDuration with favorites dialog", groupPage.contains("moveDuration = 240"))
        assertTrue("Group page ungrouped header must support passive elastic drag and glow", groupPage.contains("enablePassiveElasticCard(rowView, radius)"))

        val favoritesDialog = SourceContract.read("ui/activity/SettingsFavoritesDialogs.kt")
        assertTrue("Favorites reorder must use LumenReorderCallback", favoritesDialog.contains("LumenReorderCallback("))
        assertTrue("Favorites reorder must use ReorderDepthMotion", favoritesDialog.contains("ReorderDepthMotion()"))
        assertTrue("Favorites reorder must implement ReorderMotion hooks", favoritesDialog.contains("object : ReorderMotion"))
        assertEquals(
            "Favorites reorder must wire transform-only onVisualMovement on both ReorderDepthMotion and LumenReorderCallback",
            2,
            Regex(Regex.escape("onVisualMovement = { notifyPreparedSkinSurfaceTransformChanged(it) }")).findAll(favoritesDialog).count()
        )
        assertTrue("Favorites reorder must trigger drop recoil via ReorderMotion", favoritesDialog.contains("reorderMotion.drop(view)"))
        assertTrue("Favorites reorder must dispose LumenReorderCallback on detach", favoritesDialog.contains("reorder.dispose()"))
        assertTrue("Favorites reorder must cancel depth motion on recycled holders", favoritesDialog.contains("onRecycleRow(holder.itemView)"))

        assertTrue("ModalPresenter must wire LumenRecoil for anchored and bubble return landings", modalPresenter.contains("LumenRecoil.start("))
        assertTrue("ModalPresenter must cancel prior recoil when reopening from an anchor", modalPresenter.contains("morphAnchor?.let(LumenRecoil::cancel)"))
        assertTrue("ModalPresenter must support recoilAnchor for covering sub-panels", modalPresenter.contains("recoilAnchor?.takeIf { it !== morphAnchor }?.let(LumenRecoil::cancel)"))
        assertTrue("ModalPresenter must fall back to recoilAnchor when morphAnchor is null", modalPresenter.contains("val effectiveRecoilAnchor = morphAnchor ?: recoilAnchor"))
        val modalContainer = KotlinSourceScanner.functions(modalPresenter, "createModalContainer").single()
        assertTrue("Modal containers must disable clipChildren so sub-panel anchors can recoil cleanly", modalContainer.contains("clipChildren = false"))
        assertTrue("Modal containers must disable clipToPadding so sub-panel anchors can recoil cleanly", modalContainer.contains("clipToPadding = false"))

        val homePresenter = SourceContract.read("ui/activity/SettingsHomePresenter.kt")
        assertTrue("Settings home page contents must disable clipChildren for entry card recoil", homePresenter.contains("clipChildren = false"))
        assertTrue("Settings home page contents must disable clipToPadding for entry card recoil", homePresenter.contains("clipToPadding = false"))

        val diagnostics = SourceContract.read("ui/activity/DiagnosticsActivity.kt")
        val diagnosticsToolbar = KotlinSourceScanner.functions(diagnostics, "buildToolbar").single()
        assertTrue("DiagnosticsActivity toolbar must disable clipChildren for elastic buttons", diagnosticsToolbar.contains("clipChildren = false"))
        assertTrue("DiagnosticsActivity toolbar must disable clipToPadding for elastic buttons", diagnosticsToolbar.contains("clipToPadding = false"))
        val exportPreview = KotlinSourceScanner.functions(diagnostics, "showExportPreview").single()
        assertTrue("Diagnostics export preview must anchor morph and recoil to its trigger button", exportPreview.contains("morphAnchor = anchor"))
        val dismissExportPreview = KotlinSourceScanner.functions(diagnostics, "dismissExportPreviewDialog").single()
        assertTrue("Diagnostics export preview dismiss must route through tryDismissAnchored for recoil", dismissExportPreview.contains("ModalPresenter.tryDismissAnchored("))

        val backup = SourceContract.read("ui/activity/SettingsBackupActivity.kt")
        assertTrue("SettingsBackupActivity must disable clipChildren for elastic controls and recoil", backup.contains("clipChildren = false"))
        assertTrue("SettingsBackupActivity must disable clipToPadding for elastic controls and recoil", backup.contains("clipToPadding = false"))

        val installPreview = KotlinSourceScanner.functions(
            SourceContract.read("plugin/ui/PluginInstallPreviewDialog.kt"),
            "showInstallPreview"
        ).single()
        assertTrue("PluginInstallPreviewDialog.showInstallPreview must forward anchor for morph and recoil", installPreview.contains("anchor = anchor"))
    }

    @Test
    fun allSlidersUseContinuousSkinCapsuleLumenSliderWithoutLegacySeekBar() {
        val seekBarOffenders = SourceContract.allMainKotlinSources()
            .filter { (_, content) ->
                content.contains("android.widget.SeekBar") || Regex("""\bSeekBar\s*\(""").containsMatchIn(content)
            }
            .map { it.first }
        assertTrue(
            "Production Kotlin sources must not regress to legacy SeekBar; use LumenSlider CAPSULE instead: $seekBarOffenders",
            seekBarOffenders.isEmpty()
        )

        val skinnedSlider = KotlinSourceScanner.functions(
            SourceContract.read("ui/skin/activity/SkinnedActivity.kt"),
            "configurePreparedSkinSlider"
        ).single()
        assertTrue(skinnedSlider.contains("LumenSliderShape.CAPSULE"))
        assertTrue(skinnedSlider.contains("showTicks = false"))

        val bgPresenter = SourceContract.read("ui/activity/HostBackgroundPresenter.kt")
        val bgSlider = KotlinSourceScanner.functions(bgPresenter, "slider").single()
        assertTrue(bgSlider.contains("LumenSlider(activity)"))
        assertTrue(bgSlider.contains("configurePreparedSkinSlider("))
        assertTrue(bgSlider.contains("step = 0f"))
        assertTrue(bgSlider.contains("LumenSliderShape.CAPSULE"))
        assertTrue(bgSlider.contains("showTicks = false"))
        assertTrue(bgSlider.contains("!view.isDragging"))
        assertTrue(bgPresenter.after("private fun dispose()").contains("sliders.forEach(LumenSlider::dispose)"))
        val bgShow = KotlinSourceScanner.functions(bgPresenter, "show").single()
        assertTrue(bgShow.contains("clipChildren = false"))
        assertTrue(bgShow.contains("clipToPadding = false"))

        val cardSpacing = SourceContract.read("ui/activity/HostHomeCardSpacingDialogs.kt")
        assertTrue(cardSpacing.contains("LumenSlider(this)"))
        assertTrue(cardSpacing.contains("configurePreparedSkinSlider("))
        assertTrue(cardSpacing.contains("step = 0f"))
        assertTrue(cardSpacing.contains("LumenSliderShape.CAPSULE"))
        assertTrue(cardSpacing.contains("showTicks = false"))
        assertTrue(cardSpacing.contains("sliders.forEach(LumenSlider::dispose)"))

        val cardRadius = SourceContract.read("ui/activity/HostVideoCardRadiusDialogs.kt")
        assertTrue(cardRadius.contains("LumenSlider(this)"))
        assertTrue(cardRadius.contains("configurePreparedSkinSlider("))
        assertTrue(cardRadius.contains("step = 0f"))
        assertTrue(cardRadius.contains("LumenSliderShape.CAPSULE"))
        assertTrue(cardRadius.contains("showTicks = false"))
        assertTrue(cardRadius.contains("slider.dispose()"))

        val pluginUi = SourceContract.read("plugin/ui/PluginManagementDialogController.kt")
        val pluginSettings = KotlinSourceScanner.functions(pluginUi, "showSettingsDialog").single()
        assertTrue(pluginSettings.contains("sliders.forEach(LumenSlider::dispose)"))
        assertTrue(pluginSettings.contains("clipChildren = false"))
        val pluginDeclarative = KotlinSourceScanner.functions(pluginUi, "renderDeclarativeControl").single()
        assertTrue(pluginDeclarative.contains("step = 0f"))
        assertTrue(pluginDeclarative.contains("LumenSliderShape.CAPSULE"))
        assertTrue(pluginDeclarative.contains("showTicks = false"))
        assertTrue(pluginDeclarative.contains("if (!slider.isDragging)"))
        assertFalse(
            "Plugin slider must dispose on modal dismiss rather than transient detach",
            pluginDeclarative.contains("onViewDetachedFromWindow")
        )

        val settingsScope = SourceContract.read("ui/meguviz/SettingsScope.kt")
        assertTrue(settingsScope.contains("session.onRelease(ref) { view.dispose() }"))
        val scopeSlider = settingsScope.after("fun LinearSettingsScope.sliderRow(").before("internal fun settingsComponent(")
        assertTrue(scopeSlider.contains("step = 0f"))
        assertTrue(scopeSlider.contains("LumenSliderShape.CAPSULE"))
        assertTrue(scopeSlider.contains("showTicks = false"))
        assertTrue(scopeSlider.contains("configurePreparedSkinSlider("))
        assertTrue(scopeSlider.contains("!slider.isDragging"))

        val subtitleDialog = SourceContract.read("hook/feature/SubtitleStyleDialog.kt")
        assertTrue(subtitleDialog.contains("LumenSlider(context)"))
        assertTrue(subtitleDialog.contains("LumenSliderAppearance.Skin(null)"))
        assertTrue(subtitleDialog.contains("step = 0f"))
        assertTrue(subtitleDialog.contains("LumenSliderShape.CAPSULE"))
        assertTrue(subtitleDialog.contains("showTicks = false"))
        assertTrue(subtitleDialog.contains("clipChildren = false"))
        assertTrue(subtitleDialog.contains("clipToPadding = false"))
        assertTrue(subtitleDialog.contains("HostThreadGuard.run(\"subtitle_style.slider\")"))
        assertTrue(subtitleDialog.contains("HostThreadGuard.run(\"subtitle_style.dismiss\")"))
        assertTrue(subtitleDialog.contains("sliders.forEach(LumenSlider::dispose)"))
    }
}
