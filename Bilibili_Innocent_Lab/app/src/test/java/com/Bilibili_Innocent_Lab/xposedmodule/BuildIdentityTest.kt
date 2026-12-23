// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Manifest 声明的类与 activity-alias 以 namespace 为准；applicationId 后缀只改安装身份，
 * 不能拿来拼类名。这里用生成的 BuildConfig 类包名锚定同一个 namespace。
 */
class BuildIdentityTest {
    @Test fun moduleClassPackageMatchesGeneratedBuildConfigPackage() {
        assertEquals(BuildConfig::class.java.packageName, BuildConfig.MODULE_CLASS_PACKAGE)
    }
}
