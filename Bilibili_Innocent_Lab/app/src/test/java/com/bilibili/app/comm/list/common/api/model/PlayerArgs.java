// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.app.comm.list.common.api.model;

import com.google.gson.annotations.SerializedName;

public class PlayerArgs {
    public int unannotatedDuration;

    @SerializedName("aid")
    public long aid;

    @SerializedName("is_live")
    public int isLive;

    @SerializedName("room_id")
    public long roomId;

    @SerializedName("epid")
    public long epid;

    @SerializedName("pgc_season_id")
    public long pgcSeasonId;

    @SerializedName("duration_ms")
    public int durationMs;

    @SerializedName("duration")
    public int fakeDuration;

    public long getDuration() { return fakeDuration; }
}
