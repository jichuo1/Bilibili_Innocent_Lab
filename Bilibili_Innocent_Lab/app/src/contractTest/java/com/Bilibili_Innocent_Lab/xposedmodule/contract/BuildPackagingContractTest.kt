// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.contract

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 构建打包、APK 运行期元数据与资源收缩安全契约。
 *
 * 守门 `app/build.gradle.kts`、`res/xml/locales_config.xml`、`res/raw/keep.xml` 与启动器图标回退基线，
 * 防止无意剔除运行期必需元数据、放行越界 ZIP 条目或裸开 `tools:shrinkMode="strict"` 引发 Release 静默缺资源。
 */
class BuildPackagingContractTest {

    @Test
    fun packagingBlockPreservesCriticalRuntimeAndLicenseMetadata() {
        val appBuild = SourceContract.readRepoFile("app/build.gradle.kts")
        val packagingCode = KotlinSourceScanner.code(
            appBuild.after("    packaging {").before("\n    sourceSets {")
        )
        assertTrue(
            "packaging block must preserve useLegacyPackaging = false for 16KB STORED jniLibs alignment",
            packagingCode.contains("useLegacyPackaging = false")
        )

        val protectedTokens = listOf(
            "META-INF/xposed",
            "java_init.list",
            "module.prop",
            "scope.list",
            "entities.properties",
            "kotlin_builtins",
            "DebugProbesKt.bin",
            "LICENSE",
            "NOTICE"
        )
        for (token in protectedTokens) {
            assertFalse(
                "app/build.gradle.kts packaging block must not exclude critical metadata '$token'",
                packagingCode.contains(token, ignoreCase = true)
            )
        }

        // 显式锚定 locales_config.xml，确保修改语言配置时能被 contractsFor 反向命中。
        assertTrue(
            "Missing manifest localeConfig file: src/main/res/xml/locales_config.xml",
            SourceContract.file("src/main/res/xml/locales_config.xml").isFile
        )
    }

    @Test
    fun verifyMediaApkGuardsZipEntrySafetyRuntimeMetadataAndBundledLicenses() {
        val appBuild = SourceContract.readRepoFile("app/build.gradle.kts")
        val verifyTaskCode = KotlinSourceScanner.code(
            appBuild
                .after("abstract class VerifyMediaApk")
                .before("abstract class VerifyPluginRuntimeAbiDexTask")
        )

        assertTrue(
            "VerifyMediaApk must reject ZIP entries starting with '/'",
            verifyTaskCode.contains("startsWith(\"/\")") || verifyTaskCode.contains("startsWith('/')")
        )
        assertTrue(
            "VerifyMediaApk must reject ZIP entries containing backslash '\\\\'",
            verifyTaskCode.contains("\\\\")
        )
        assertTrue(
            "VerifyMediaApk must reject ZIP path traversal segments ('..')",
            verifyTaskCode.contains("\"..\"")
        )

        val requiredMetadataEntries = listOf(
            "META-INF/xposed/java_init.list",
            "META-INF/xposed/module.prop",
            "META-INF/xposed/scope.list",
            "org/commonmark/internal/util/entities.properties",
            "kotlin/kotlin.kotlin_builtins"
        )
        for (entry in requiredMetadataEntries) {
            assertTrue(
                "VerifyMediaApk must verify non-empty runtime metadata entry '$entry'",
                verifyTaskCode.contains("\"$entry\"")
            )
        }

        assertTrue(
            "VerifyMediaApk must verify bundled license/notice files under assets/",
            verifyTaskCode.contains("\"assets/\"") &&
                verifyTaskCode.contains("license", ignoreCase = true) &&
                verifyTaskCode.contains("notice", ignoreCase = true)
        )
    }

    @Test
    fun launcherIconsKeepAdaptiveVectorsAndXxhdpiRasterPreviewFallback() {
        val appDir = File(SourceContract.projectRoot(), "app")
        val requiredIcons = listOf(
            "src/main/res/mipmap-anydpi-v26/ic_launcher.xml",
            "src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml",
            "src/main/res/mipmap-xxhdpi/ic_launcher.png"
        )
        for (relativePath in requiredIcons) {
            assertTrue(
                "Required launcher icon asset missing: $relativePath",
                File(appDir, relativePath).isFile
            )
        }
        assertFalse(
            "Unused template layout src/main/res/layout/activity_main.xml should remain removed",
            File(appDir, "src/main/res/layout/activity_main.xml").exists()
        )
    }

    @Test
    fun resourceShrinkingKeepXmlNeverEnablesBareStrictModeWithoutExplicitKeepRules() {
        val keepFile = File(SourceContract.projectRoot(), "app/src/main/res/raw/keep.xml")
        if (!keepFile.isFile) {
            return
        }
        val xmlWithoutComments = XML_COMMENT_REGEX.replace(SourceContract.normalize(keepFile.readText()), "")
        if (STRICT_SHRINK_MODE_REGEX.containsMatchIn(xmlWithoutComments)) {
            assertTrue(
                "src/main/res/raw/keep.xml must never enable tools:shrinkMode=\"strict\" without explicit tools:keep rules",
                EXPLICIT_TOOLS_KEEP_REGEX.containsMatchIn(xmlWithoutComments)
            )
        }
    }

    private companion object {
        val XML_COMMENT_REGEX = Regex("<!--[\\s\\S]*?-->")
        val STRICT_SHRINK_MODE_REGEX = Regex("""shrinkMode\s*=\s*["']strict["']""")
        val EXPLICIT_TOOLS_KEEP_REGEX = Regex("""tools:keep\s*=\s*["'][^"'\s][^"']*["']""")
    }
}
