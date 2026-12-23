// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.skin.background

import android.Manifest
import android.content.Intent
import android.provider.MediaStore

internal object LiquidBackgroundPickerPolicy {
    const val MIME_TYPE = "image/*"

    /** 相册通道需要的读图权限：33+ 用 READ_MEDIA_IMAGES，27–32 用 READ_EXTERNAL_STORAGE。 */
    fun galleryPermission(sdkInt: Int): String =
        if (sdkInt >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE

    fun galleryIntent(): Intent =
        Intent(Intent.ACTION_PICK).setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MIME_TYPE)
}
