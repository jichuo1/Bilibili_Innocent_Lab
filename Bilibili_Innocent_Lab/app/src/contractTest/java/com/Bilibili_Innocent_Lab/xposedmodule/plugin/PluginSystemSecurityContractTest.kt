// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.contract.KotlinSourceScanner
import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3 插件系统全链路安全与隔离契约门禁：
 * 1. `PluginPayloadProvider` 校验可信调用者 UID、拒绝任何写入模式，并已在 `AndroidManifest.xml` 注册；
 * 2. `PluginApiBridgeClassLoader` 阻断宿主、LSPosed、Meguviz 与 VMDebug 等敏感包前缀及 Xposed 资源；
 * 3. `KavaMemberLookup` 将 `PluginApiBridgeClassLoader` 及其子加载器标记为不可缓存，避免泄漏进持久化 `loaderCaches`；
 * 4. `RemoteHookConfigContract.KEY_PLUGIN_INDEX_DIGEST` 受远端摘要保护、不进 `SettingsCatalog`、禁止 `LiveHookConfigState` 热更新；
 * 5. 宿主协调器在 `pluginIndexDigest` 为空时不建立运行会话，也不触发 `PluginBootstrap`；
 * 6. `HostReceiptHost` 保留 `AgentSessionAndUiWiringContractTest` 锚点并独立支持 `HostReceiptWire.PLUGIN_DIAGNOSTICS`，不改核心诊断 schema v3；
 * 7. `PluginSettingsStore` / `DeclarativePluginSettingsRenderer` / `PluginRuntimeDiagnostics` 保持命名空间、UI 与遥测隔离。
 */
class PluginSystemSecurityContractTest {

    @Test
    fun payloadProviderBridgeClassLoaderAndKavaCacheEnforceSandboxIsolation() {
        val manifest = SourceContract.read("src/main/AndroidManifest.xml")
        assertTrue(
            "AndroidManifest.xml must declare PluginPayloadProvider",
            manifest.contains("PluginPayloadProvider")
        )
        assertTrue(
            "AndroidManifest.xml must bind \${applicationId}.plugin.payload authority",
            manifest.contains("\${applicationId}.plugin.payload")
        )

        val providerPath = "provider/PluginPayloadProvider.kt"
        val raw = SourceContract.read(providerPath)
        val code = KotlinSourceScanner.code(raw)
        assertTrue(
            "PluginPayloadProvider must check Binder.getCallingUid()",
            code.contains("Binder.getCallingUid()")
        )
        assertTrue(
            "PluginPayloadProvider must verify trusted target package or enforceTrustedCaller",
            code.contains("TARGET_PACKAGE") || code.contains("tv.danmaku.bili")
        )
        assertTrue(
            "PluginPayloadProvider must throw SecurityException on untrusted caller",
            code.contains("SecurityException")
        )
        assertTrue(
            "PluginPayloadProvider must declare PATH_SETTINGS = \"plugin_settings\"",
            code.contains("PATH_SETTINGS") && code.contains("\"plugin_settings\"")
        )

        val queryFn = KotlinSourceScanner.function(
            listOf(providerPath to raw),
            "query",
            "PluginPayloadProvider.query"
        )
        val queryCode = KotlinSourceScanner.code(queryFn)
        val enforceFirstIdx = listOf(
            queryCode.indexOf("enforceTrustedCaller("),
            queryCode.indexOf("Binder.getCallingUid()")
        ).filter { it >= 0 }.minOrNull() ?: -1
        val pathSettingsIdx = queryCode.indexOf("PATH_SETTINGS")
        assertTrue("PluginPayloadProvider.query must handle PATH_SETTINGS", pathSettingsIdx >= 0)
        assertTrue("PluginPayloadProvider.query must enforce caller trust", enforceFirstIdx >= 0)
        val enforceForSettings = enforceFirstIdx < pathSettingsIdx ||
            queryCode.indexOf("enforceTrustedCaller(", startIndex = pathSettingsIdx) >= 0 ||
            queryCode.indexOf("Binder.getCallingUid()", startIndex = pathSettingsIdx) >= 0
        assertTrue("PluginPayloadProvider.query must enforce trusted caller for PATH_SETTINGS", enforceForSettings)
        assertFalse(
            "PluginPayloadProvider.query must stay strictly read-only",
            queryCode.contains("MODE_WRITE_ONLY") || queryCode.contains("MODE_READ_WRITE")
        )

        val openFile = KotlinSourceScanner.function(
            listOf(providerPath to raw),
            "openFile",
            "PluginPayloadProvider.openFile"
        )
        val openFileCode = KotlinSourceScanner.code(openFile)
        assertTrue(
            "openFile must validate caller trust",
            openFileCode.contains("enforceTrustedCaller") || openFileCode.contains("Binder.getCallingUid()")
        )
        assertTrue("openFile must strictly allow only read-only mode \"r\"", openFileCode.contains("\"r\""))
        assertTrue("openFile must open ParcelFileDescriptor in MODE_READ_ONLY", openFileCode.contains("MODE_READ_ONLY"))
        assertFalse("openFile must never use MODE_WRITE_ONLY", openFileCode.contains("MODE_WRITE_ONLY"))
        assertFalse("openFile must never use MODE_READ_WRITE", openFileCode.contains("MODE_READ_WRITE"))

        for (mutator in listOf("insert", "update", "delete")) {
            val fn = KotlinSourceScanner.function(
                listOf(providerPath to raw),
                mutator,
                "PluginPayloadProvider.$mutator"
            )
            val fnCode = KotlinSourceScanner.code(fn)
            assertTrue(
                "PluginPayloadProvider.$mutator must reject writes",
                fnCode.contains("UnsupportedOperationException") ||
                    fnCode.contains("SecurityException") ||
                    fnCode.contains("return null") ||
                    fnCode.contains("return 0")
            )
        }

        val bridgePath = "plugin/sandbox/PluginApiBridgeClassLoader.kt"
        val bridgeRaw = SourceContract.read(bridgePath)
        val bridgeCode = KotlinSourceScanner.code(bridgeRaw)
        val headerEnd = bridgeCode.indexOf("override fun loadClass").let { if (it > 0) it else bridgeCode.length }
        assertTrue(
            "PluginApiBridgeClassLoader must pass ClassLoader(null) for dual-parent zero-leakage firewall",
            Regex("""class\s+PluginApiBridgeClassLoader\b[\s\S]*?:\s*ClassLoader\s*\(\s*null\s*\)""")
                .containsMatchIn(bridgeCode.substring(0, headerEnd))
        )
        for (blockedPrefix in listOf(
            "com.Bilibili_Innocent_Lab.",
            "io.github.libxposed.",
            "io.github.jichuo1."
        )) {
            assertTrue("PluginApiBridgeClassLoader must block prefix '$blockedPrefix'", bridgeCode.contains("\"$blockedPrefix\""))
        }
        assertTrue("PluginApiBridgeClassLoader must allow plugin-api prefix", bridgeCode.contains("com.bilab.plugin.api."))
        assertTrue("PluginApiBridgeClassLoader must throw ClassNotFoundException when blocked", bridgeCode.contains("ClassNotFoundException"))

        val loadClass = KotlinSourceScanner.function(
            listOf(bridgePath to bridgeRaw),
            "loadClass",
            "PluginApiBridgeClassLoader.loadClass"
        )
        val loadClassCode = KotlinSourceScanner.code(loadClass)
        val throwIndex = loadClassCode.indexOf("ClassNotFoundException")
        val parentCallIndex = listOf(
            loadClassCode.indexOf("super.loadClass"),
            loadClassCode.indexOf("parent")
        ).filter { it >= 0 }.minOrNull() ?: Int.MAX_VALUE
        assertTrue(
            "loadClass must reject blocked classes before delegating to parent",
            throwIndex in 0 until parentCallIndex ||
                loadClassCode.contains("isBlocked") ||
                loadClassCode.contains("isAllowed")
        )
        val hasResourceGuard = KotlinSourceScanner.functions(bridgeRaw, "getResource").isNotEmpty() ||
            KotlinSourceScanner.functions(bridgeRaw, "findResource").isNotEmpty()
        assertTrue("PluginApiBridgeClassLoader must guard resource lookups against host/xposed leakage", hasResourceGuard)

        val lookupPath = "runtime/KavaMemberLookup.kt"
        val lookupRaw = SourceContract.read(lookupPath)
        val isolatedCheck = KotlinSourceScanner.function(
            listOf(lookupPath to lookupRaw),
            "isIsolatedOrDynamicLoader",
            "KavaMemberLookup.isIsolatedOrDynamicLoader"
        )
        val isolatedCode = KotlinSourceScanner.code(isolatedCheck)
        assertTrue("isIsolatedOrDynamicLoader must inspect ClassLoader parent chain", isolatedCode.contains(".parent"))
        assertTrue(
            "isIsolatedOrDynamicLoader must detect plugin package or PluginApiBridgeClassLoader",
            isolatedCode.contains("com.Bilibili_Innocent_Lab.xposedmodule.plugin.") ||
                isolatedCode.contains("PluginApiBridgeClassLoader")
        )
        val loaderCacheFn = KotlinSourceScanner.function(
            listOf(lookupPath to lookupRaw),
            "loaderCache",
            "KavaMemberLookup.loaderCache"
        )
        val loaderCacheCode = KotlinSourceScanner.code(loaderCacheFn)
        val uncachedReturn = loaderCacheCode.after("if (!isCacheableLoader(loader))").before("synchronized(loaderCaches)")
        assertTrue(
            "Uncacheable plugin loaders must return an ephemeral LoaderCache before loaderCaches access",
            uncachedReturn.contains("return LoaderCache()")
        )
    }

    @Test
    fun remoteDigestAndHookEntryProtectPluginBootstrapBoundary() {
        val contractPath = "settings/remote/RemoteHookConfigContract.kt"
        val contractRaw = SourceContract.read(contractPath)
        val contractCode = KotlinSourceScanner.code(contractRaw)

        assertTrue(
            "RemoteHookConfigContract must declare KEY_PLUGIN_INDEX_DIGEST",
            contractCode.contains("KEY_PLUGIN_INDEX_DIGEST") && contractCode.contains("\"plugin_index_digest\"")
        )
        val runtimeKeys = KotlinSourceScanner.property(
            listOf(contractPath to contractRaw),
            "runtimeKeys",
            "RemoteHookConfigContract.runtimeKeys"
        )
        assertTrue(
            "runtimeKeys must include KEY_PLUGIN_INDEX_DIGEST",
            KotlinSourceScanner.code(runtimeKeys).contains("KEY_PLUGIN_INDEX_DIGEST")
        )
        val digestFn = KotlinSourceScanner.function(
            listOf(contractPath to contractRaw),
            "digest",
            "RemoteHookConfigContract.digest"
        )
        assertTrue(
            "RemoteHookConfigContract.digest must cover KEY_PLUGIN_INDEX_DIGEST",
            KotlinSourceScanner.code(digestFn).contains("KEY_PLUGIN_INDEX_DIGEST")
        )

        val catalogRaw = SourceContract.read("settings/backup/SettingsCatalog.kt")
        assertFalse(
            "SettingsCatalog must never include KEY_PLUGIN_INDEX_DIGEST",
            catalogRaw.contains("KEY_PLUGIN_INDEX_DIGEST") || catalogRaw.contains("plugin_index_digest")
        )
        assertFalse(
            "SettingsCatalog must never merge plugin namespace keys",
            catalogRaw.contains("PluginSettingKeySpace")
        )

        val livePath = "hook/config/LiveHookConfigState.kt"
        val liveRaw = SourceContract.read(livePath)
        val liveApply = KotlinSourceScanner.function(
            listOf(livePath to liveRaw),
            "apply",
            "LiveHookConfigState.apply"
        )
        val liveApplyCode = KotlinSourceScanner.code(liveApply)
        assertFalse(
            "LiveHookConfigState.apply must never allow hot-updating KEY_PLUGIN_INDEX_DIGEST",
            Regex("""allowed\s*(?:\+=|\.add\()\s*[^;\n]*(?:KEY_PLUGIN_INDEX_DIGEST|"plugin_index_digest")""")
                .containsMatchIn(liveApplyCode)
        )

        val hook = SourceContract.read("hook/HookEntry.kt")
        val coordinator = SourceContract.read("plugin/runtime/HostPluginCoordinator.kt")
        val authorized = KotlinSourceScanner.functions(hook, "performAuthorizationAndInstall").single()
        assertTrue(authorized.indexOf("if (!config.authorized)") in 0 until authorized.indexOf("hostPlugins.acceptAuthorizedConfig("))
        assertTrue(authorized.indexOf("hostPlugins.acceptAuthorizedConfig(hookConfig,") in 0 until authorized.indexOf("installer(appContext)"))
        assertFalse(KotlinSourceScanner.code(hook).contains("PluginBootstrap.bootstrap("))

        val accept = KotlinSourceScanner.functions(coordinator, "acceptAuthorizedConfig").single()
        assertTrue(accept.contains("RemoteHookConfigContract.KEY_PLUGIN_INDEX_DIGEST"))
        assertTrue(accept.indexOf("pluginIndexDigest.isBlank()") in 0 until accept.indexOf("Session("))

        val start = KotlinSourceScanner.functions(coordinator, "start").single()
        assertTrue(start.indexOf("!started.compareAndSet(false, true)") in 0 until start.indexOf("Thread("))
        assertTrue(start.contains("StartupTrace.measure(\"plugin.bootstrap\") { activate(context) }"))
        assertTrue(KotlinSourceScanner.functions(coordinator, "activate").single().contains("PluginBootstrap.bootstrap("))

        val media = KotlinSourceScanner.functions(hook, "installSubprocessAuthorizedHooks").single()
        assertTrue(media.indexOf("buildFrameInterpolationInstaller(") in 0 until media.indexOf("hostPlugins.onMediaCoreInstalled("))
        assertTrue(authorized.contains("if (applicationOnCreateCompleted.get()) hostPlugins.onMainStartupReady(appContext)"))
        assertTrue(hook.contains("(args.firstOrNull() as? android.app.Application)?.let(hostPlugins::onMainStartupReady)"))
        assertTrue(KotlinSourceScanner.functions(coordinator, "onMainStartupReady").single().contains("takeIf { it.isMainProcess }"))
        assertTrue(KotlinSourceScanner.functions(coordinator, "onMediaCoreInstalled").single().contains("takeUnless { it.isMainProcess }"))
    }

    @Test
    fun receiptsSettingsUiAndDiagnosticsStayIsolatedFromCoreStores() {
        val hostPath = "runtime/HostReceiptHost.kt"
        val hostRaw = SourceContract.read(hostPath)
        assertTrue(
            "HostReceiptHost must preserve AgentSessionAndUiWiringContractTest literal allowlist condition",
            hostRaw.contains("channel != HostReceiptWire.DIAGNOSTICS && channel !in MineComponentSnapshotCodec.ALLOWED_SURFACES")
        )
        val hostCode = KotlinSourceScanner.code(hostRaw)
        assertTrue(
            "HostReceiptHost must route PLUGIN_DIAGNOSTICS queries to PluginRuntimeDiagnostics.response(nonce)",
            hostCode.contains("HostReceiptWire.PLUGIN_DIAGNOSTICS") &&
                hostCode.contains("PluginRuntimeDiagnostics.response(nonce)")
        )
        val publishFn = KotlinSourceScanner.function(
            listOf(hostPath to hostRaw),
            "publish",
            "HostReceiptHost.publish"
        )
        val publishCode = KotlinSourceScanner.code(publishFn)
        assertTrue(
            "HostReceiptHost.publish must permit HostReceiptWire.PLUGIN_DIAGNOSTICS and guard parcel size",
            publishCode.contains("HostReceiptWire.PLUGIN_DIAGNOSTICS") &&
                publishCode.contains("HostReceiptWire.MAX_PARCEL_BYTES")
        )

        val registryRaw = SourceContract.read("runtime/HostReceiptRegistry.kt")
        val registryCode = KotlinSourceScanner.code(registryRaw)
        assertTrue(
            "HostReceiptRegistry must handle HostReceiptWire.PLUGIN_DIAGNOSTICS via PluginRuntimeDiagnostics",
            registryCode.contains("HostReceiptWire.PLUGIN_DIAGNOSTICS") &&
                registryCode.contains("PluginRuntimeDiagnostics.")
        )

        val coreDiagRaw = SourceContract.read("runtime/HostRuntimeDiagnostics.kt")
        val coreDiagCode = KotlinSourceScanner.code(coreDiagRaw)
        assertTrue(
            "HostRuntimeDiagnosticsCodec must stay on CURRENT_SCHEMA_VERSION = 3",
            coreDiagCode.contains("const val CURRENT_SCHEMA_VERSION = 3")
        )
        assertFalse(
            "HostRuntimeDiagnosticsCodec must stay decoupled from plugin diagnostics",
            coreDiagCode.contains("PluginRuntimeDiagnostics") || coreDiagCode.contains("PLUGIN_DIAGNOSTICS")
        )

        val storeCode = KotlinSourceScanner.code(
            SourceContract.read("plugin/settings/PluginSettingsStore.kt")
        )
        assertTrue(
            "PluginSettingsStore must enforce PluginSettingKeySpace.requireIsolatedKey",
            storeCode.contains("PluginSettingKeySpace.requireIsolatedKey(")
        )
        assertFalse("PluginSettingsStore must never touch SettingsCatalog", storeCode.contains("SettingsCatalog"))
        assertFalse("PluginSettingsStore must never touch FeaturePreferences", storeCode.contains("FeaturePreferences"))
        assertFalse("PluginSettingsStore must never touch RUNTIME_API_KEYS", storeCode.contains("RUNTIME_API_KEYS"))

        val rendererCode = KotlinSourceScanner.code(
            SourceContract.read("plugin/ui/DeclarativePluginSettingsRenderer.kt")
        )
        assertFalse(
            "DeclarativePluginSettingsRenderer must stay pure view-model without Android View references",
            rendererCode.contains("android.view.") || rendererCode.contains("ClassLoader")
        )

        val diagCode = KotlinSourceScanner.code(
            SourceContract.read("plugin/diagnostics/PluginRuntimeDiagnostics.kt")
        )
        assertFalse(
            "PluginRuntimeDiagnostics must not couple to HostRuntimeDiagnosticsCodec or RUNTIME_API_KEYS",
            diagCode.contains("HostRuntimeDiagnosticsCodec") || diagCode.contains("RUNTIME_API_KEYS")
        )
    }

    @Test
    fun pluginStoreStaysInModuleProcessAndEnforcesOfficialIntegrity() {
        val hookSources = SourceContract.mainSourcesUnder("hook")
        assertTrue("Expected hook sources to be present", hookSources.isNotEmpty())
        for ((path, raw) in hookSources) {
            val code = KotlinSourceScanner.code(raw)
            assertFalse(
                "Host hook source '$path' must never reference OfficialPluginCatalogClient",
                code.contains("OfficialPluginCatalogClient")
            )
            assertFalse(
                "Host hook source '$path' must never reference PluginPackageDownloader",
                code.contains("PluginPackageDownloader")
            )
            assertFalse(
                "Host hook source '$path' must never import or call plugin.store.*",
                code.contains("plugin.store.")
            )
        }

        val downloaderPath = "plugin/store/PluginPackageDownloader.kt"
        val downloaderCode = KotlinSourceScanner.code(SourceContract.read(downloaderPath))
        assertTrue(
            "PluginPackageDownloader must enforce BilpPackageBudgets.MAX_V2_PACKAGE_BYTES",
            downloaderCode.contains("BilpPackageBudgets.MAX_V2_PACKAGE_BYTES")
        )
        assertTrue(
            "PluginPackageDownloader must compare SHA-256 via constant-time MessageDigest.isEqual",
            downloaderCode.contains("MessageDigest.isEqual(")
        )
        assertTrue(
            "PluginPackageDownloader must open connections through openSafeRedirectedConnection",
            downloaderCode.contains("openSafeRedirectedConnection(")
        )

        val transportPath = "runtime/GitHubTransport.kt"
        val transportRaw = SourceContract.read(transportPath)
        val redirectFn = KotlinSourceScanner.function(
            listOf(transportPath to transportRaw),
            "openSafeRedirectedConnection",
            "GitHubTransport.openSafeRedirectedConnection"
        )
        val redirectCode = KotlinSourceScanner.code(redirectFn)
        val allowCheckWindow = redirectCode.before("open(currentUrl)")
        assertTrue(
            "Shared redirects must enforce HTTPS and the caller's route before opening a connection",
            allowCheckWindow.contains("isAllowedHttpsUrl(currentUrl)") &&
                allowCheckWindow.contains("isAllowedRouteUrl(currentUrl)") &&
                downloaderCode.contains("isAllowedRouteUrl = OfficialPluginCatalogConfig::isAllowedRedirectUrl")
        )
        assertTrue(
            "openSafeRedirectedConnection must disable implicit redirect following",
            redirectCode.contains("instanceFollowRedirects = false")
        )
        val allowedCheckFn = KotlinSourceScanner.function(
            listOf(transportPath to transportRaw),
            "isAllowedHttpsUrl",
            "GitHubTransport.isAllowedHttpsUrl"
        )
        val allowedCheckCode = KotlinSourceScanner.code(allowedCheckFn)
        assertTrue(
            "isAllowedHttpsUrl must strictly enforce HTTPS",
            allowedCheckCode.contains("\"https\"") && allowedCheckCode.contains("url.protocol.equals")
        )

        val controllerPath = "plugin/ui/PluginManagementDialogController.kt"
        val controllerRaw = SourceContract.read(controllerPath)
        val startDownloadFn = KotlinSourceScanner.function(
            listOf(controllerPath to controllerRaw),
            "startCatalogDownload",
            "PluginManagementDialogController.startCatalogDownload"
        )
        val startDownloadCode = KotlinSourceScanner.code(startDownloadFn)
        val verifyWindow = startDownloadCode.before("presentPreviewAndCommit(")
        assertTrue(
            "startCatalogDownload must force allowExternalSelfSigned = false for official repository installs",
            verifyWindow.contains("allowExternalSelfSigned = false") &&
                startDownloadCode.after("presentPreviewAndCommit(").contains("allowExternalSelfSigned = false")
        )
        assertTrue(
            "startCatalogDownload must inspect downloaded .bilp via PluginInstallPreviewCoordinator.inspectPackageFile",
            verifyWindow.contains("PluginInstallPreviewCoordinator.inspectPackageFile(")
        )
        assertTrue(
            "startCatalogDownload must require PluginTrustOrigin.OFFICIAL_SIGNED",
            verifyWindow.contains("PluginTrustOrigin.OFFICIAL_SIGNED")
        )
        assertTrue(
            "startCatalogDownload must verify catalog pluginId, versionCode, and sha256 before preview",
            verifyWindow.contains("entry.pluginId") &&
                verifyWindow.contains("entry.versionCode") &&
                verifyWindow.contains("entry.sha256")
        )
    }

    @Test
    fun pluginUiMustNotUseRawPlatformAlertDialog() {
        val uiSources = com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract.mainSourcesUnder("plugin/ui")
        assertTrue("plugin/ui must contain Kotlin UI sources", uiSources.isNotEmpty())
        for ((relPath, raw) in uiSources) {
            val code = com.Bilibili_Innocent_Lab.xposedmodule.contract.KotlinSourceScanner.code(raw)
            assertFalse(
                "$relPath must use PluginModalHost / Lumen dialog styles instead of raw AlertDialog",
                code.contains("AlertDialog")
            )
        }
    }

    @Test
    fun pluginCacheCleanMustRunInGuardedDaemonThreadOffCallerThread() {
        val raw = com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract.read(
            "plugin/runtime/HostPluginPackageCache.kt"
        )
        val code = com.Bilibili_Innocent_Lab.xposedmodule.contract.KotlinSourceScanner.code(raw)
        val fnIdx = code.indexOf("fun cleanIfUnused(")
        assertTrue("HostPluginPackageCache.cleanIfUnused missing", fnIdx >= 0)
        val fnTail = code.substring(fnIdx)
        val guardAnchor = "HostThreadGuard.run(\"plugin.cache.clean\")"
        val guardIdx = fnTail.indexOf(guardAnchor)
        assertTrue("HostPluginPackageCache.cleanIfUnused must use HostThreadGuard.run(\"plugin.cache.clean\")", guardIdx >= 0)
        val beforeGuard = fnTail.substring(0, guardIdx)
        val afterGuard = fnTail.substring(guardIdx)
        assertFalse(
            "HostPluginPackageCache.cleanIfUnused must not probe noBackupFilesDir synchronously before worker dispatch",
            beforeGuard.contains("noBackupFilesDir") || beforeGuard.contains(".isDirectory")
        )
        assertTrue(
            "HostPluginPackageCache.cleanIfUnused worker must use daemon thread and probe cache inside HostThreadGuard",
            fnTail.contains("isDaemon = true") && afterGuard.contains("noBackupFilesDir")
        )
    }

    @Test
    fun pluginBootstrapPrepareCacheMustUseHostThreadGuard() {
        val raw = com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract.read(
            "plugin/runtime/PluginBootstrap.kt"
        )
        val code = com.Bilibili_Innocent_Lab.xposedmodule.contract.KotlinSourceScanner.code(raw)
        val guardAnchor = "HostThreadGuard.run(\"plugin.bootstrap.prepare_cache\")"
        val guardIdx = code.indexOf(guardAnchor)
        assertTrue("PluginBootstrap must wrap prepareCache in HostThreadGuard.run(\"plugin.bootstrap.prepare_cache\")", guardIdx >= 0)
        val callAnchor = "source.prepareCache("
        val firstCallIdx = code.indexOf(callAnchor)
        assertTrue("PluginBootstrap must call source.prepareCache", firstCallIdx >= 0)
        org.junit.Assert.assertEquals(
            "PluginBootstrap must only call source.prepareCache once inside HostThreadGuard",
            firstCallIdx,
            code.lastIndexOf(callAnchor)
        )
        assertTrue(
            "source.prepareCache must execute inside HostThreadGuard.run(\"plugin.bootstrap.prepare_cache\")",
            firstCallIdx > guardIdx && firstCallIdx - guardIdx < 300
        )
    }

    @Test
    fun defaultApplicationMustNotMigratePluginSettingsBeforeTermsAuthorization() {
        val raw = com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract.read(
            "application/DefaultApplication.kt"
        )
        val code = com.Bilibili_Innocent_Lab.xposedmodule.contract.KotlinSourceScanner.code(raw)
        assertFalse(
            "DefaultApplication must not run synchronous migrateLegacyPluginSettings on startup",
            code.contains("migrateLegacyPluginSettings(")
        )
        val termsAnchor = "if (!termsDecision.isAuthorized"
        val termsIdx = code.indexOf(termsAnchor)
        assertTrue("DefaultApplication terms authorization gate missing", termsIdx >= 0)
        val returnIdx = code.indexOf("return", termsIdx)
        assertTrue("DefaultApplication terms gate must return early", returnIdx > termsIdx)
        val scheduleAnchor = "scheduleLegacyPluginSettingsMigration("
        val scheduleIdx = code.indexOf(scheduleAnchor)
        assertTrue("DefaultApplication must schedule plugin settings migration", scheduleIdx >= 0)
        assertTrue(
            "DefaultApplication must only schedule legacy plugin settings migration after authorized terms gate",
            scheduleIdx > returnIdx
        )
    }

    @Test
    fun sharedLibraryClassLoaderAndNativeDedupStoreEnforceIsolationAndNoSymlinkContracts() {
        val sharedClPath = "plugin/sandbox/SharedPluginLibraryClassLoader.kt"
        val sharedClRaw = SourceContract.read(sharedClPath)
        val sharedClCode = KotlinSourceScanner.code(sharedClRaw)
        assertTrue(
            "SharedPluginLibraryClassLoader must extend ClassLoader(bridgeParent)",
            Regex("""class\s+SharedPluginLibraryClassLoader\b[\s\S]*?:\s*ClassLoader\s*\(\s*bridgeParent\s*\)""")
                .containsMatchIn(sharedClCode)
        )
        assertTrue(
            "SharedPluginLibraryClassLoader.loadClass must check PluginApiBridgeClassLoader.isBlockedClass before delegation",
            sharedClCode.contains("PluginApiBridgeClassLoader.isBlockedClass(")
        )
        assertTrue(
            "SharedPluginLibraryClassLoader must check matchesAnyPrefix before runtimeDelegateLoader delegation",
            sharedClCode.contains("if (matchesAnyPrefix(unwrapped, allowedClassPrefixes))")
        )
        assertTrue(
            "SharedPluginLibraryClassLoader must forbid overlapping bridge/boot prefixes in allowed shared prefixes",
            sharedClCode.contains("isReservedOrBlockedPrefix(")
        )

        val registryCode = KotlinSourceScanner.code(
            SourceContract.read("plugin/sandbox/SharedPluginRuntimeRegistry.kt")
        )
        assertTrue(
            "SharedPluginRuntimeRegistry must reject UNSIGNED_DECLARATIVE plugins",
            registryCode.contains("PluginTrustOrigin.UNSIGNED_DECLARATIVE")
        )
        assertTrue(
            "SharedPluginRuntimeRegistry must bind CacheKey/groupKey with trustOrigin and verifiedSignerSha256",
            registryCode.contains("trustOrigin.name") &&
                registryCode.contains("normalizedSigner") &&
                registryCode.contains("supportsSharedProtocol")
        )

        val storeCode = KotlinSourceScanner.code(
            SourceContract.read("plugin/sandbox/SharedNativeLibraryStore.kt")
        )
        assertTrue(
            "SharedNativeLibraryStore must use SecurePayloadStore and NOFOLLOW_LINKS",
            storeCode.contains("SecurePayloadStore.installVerified(") &&
                storeCode.contains("NOFOLLOW_LINKS")
        )
        assertFalse(
            "SharedNativeLibraryStore must never create symbolic links",
            storeCode.contains("createSymbolicLink")
        )
        assertTrue(
            "SharedNativeLibraryStore must fail closed with RESTART_REQUIRED on native version conflicts",
            storeCode.contains("MaterializeStatus.RESTART_REQUIRED")
        )
        val lockCatch = storeCode
            .after("catch (_: OverlappingFileLockException)")
            .before("if (enforcePosixPermissions)")
        assertTrue(
            "SharedNativeLibraryStore must classify directory lock/IO failures as MaterializeStatus.FAILED",
            lockCatch.contains("MaterializeStatus.FAILED")
        )
        assertFalse(
            "SharedNativeLibraryStore must never misclassify directory lock/IO failures as HASH_MISMATCH",
            lockCatch.contains("MaterializeStatus.HASH_MISMATCH")
        )

        val uiStatusCode = KotlinSourceScanner.code(
            SourceContract.read("plugin/state/MediaPluginUiStatus.kt")
        )
        val bindReadCatch = uiStatusCode
            .after("fun bindLocalFramePluginForProbe(")
            .after("repo.readInstalledPackageSnapshot(OFFICIAL_RIFE_PLUGIN_ID)")
            .before("val entry = packageSnapshot.entry")
        assertTrue(
            "bindLocalFramePluginForProbe must surface repository read errors as TransientError",
            bindReadCatch.contains("LocalFrameBindResult.TransientError(")
        )
        assertFalse(
            "bindLocalFramePluginForProbe must never tear down active frame bridge on repository read error",
            bindReadCatch.contains("clearLocalFramePluginBridge")
        )
        val inspectReadCatch = uiStatusCode
            .after("fun inspect(")
            .after("repo.readInstalledPackageSnapshot(pluginId)")
            .before("val entry = packageSnapshot.entry")
        assertTrue(
            "inspect must surface repository read errors via inspectError",
            inspectReadCatch.contains("inspectError =")
        )
        assertFalse(
            "inspect must never tear down active frame bridge on repository read error",
            inspectReadCatch.contains("clearLocalFramePluginBridge")
        )
        val noteLoaded = uiStatusCode
            .after("fun noteLocalNativeLoaded(")
            .before("fun bindLocalFramePluginForProbe(")
        assertFalse(
            "noteLocalNativeLoaded must remain lock-free to prevent L3 -> L1 lock inversion",
            noteLoaded.contains("localProbeBindLock") || noteLoaded.contains("synchronized(")
        )
        val providerRestartCheck = uiStatusCode
            .after("private fun isProviderRestartLocked(")
            .before("private fun scheduleBridgeStateLocked(")
        assertTrue(
            "isProviderRestartLocked must inspect both RIFE state and QCOM sub-channel qcomStatus()",
            providerRestartCheck.contains("provider.state") &&
                providerRestartCheck.contains("provider.qcomStatus()")
        )
    }

    @Test
    fun offlineBootstrapCacheAndCapabilityGatesPreserveSecurityBoundaries() {
        val bootstrap = SourceContract.read("plugin/runtime/PluginBootstrap.kt")
        assertTrue(bootstrap.contains("CACHED_INDEX_FILE"))
        assertTrue(bootstrap.contains("CACHED_SETTINGS_FILE"))
        assertTrue(bootstrap.contains("PluginIndexCodec.verifyDigest(decoded, pluginIndexDigest)"))
        assertTrue(bootstrap.contains("if (offlineCacheUsed)"))
        assertTrue(bootstrap.contains("isOfficialPayloadPlugin(pending.bundle)"))

        val pkgCache = SourceContract.read("plugin/runtime/HostPluginPackageCache.kt")
        val cleanFn = pkgCache.after("fun cleanIfUnused(").before("fun prepare(")
        assertTrue(cleanFn.contains("deleteCachedMetadataFiles(root)"))
        assertTrue(cleanFn.contains("processLease == null"))

        val preview = SourceContract.read("plugin/state/PluginInstallPreviewCoordinator.kt")
        assertTrue(preview.contains("HostCapabilityCatalog.unsupportedMandatoryRequirements("))
        val runtime = SourceContract.read("plugin/sandbox/TierCPluginRuntime.kt")
        assertTrue(runtime.contains("HostCapabilityCatalog.unsupportedMandatoryRequirements("))
        val tierBRuntime = SourceContract.read("plugin/runtime/TierBPluginRuntime.kt")
        assertTrue(tierBRuntime.contains("HostCapabilityCatalog.unsupportedMandatoryRequirements("))
        assertTrue(bootstrap.contains("HostCapabilityCatalog.unsupportedMandatoryRequirements("))
        assertTrue(bootstrap.contains("SecurePayloadStore.MODE_DIR_PRIVATE"))
    }
}
