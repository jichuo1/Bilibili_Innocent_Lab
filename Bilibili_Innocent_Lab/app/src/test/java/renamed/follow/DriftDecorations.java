// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package renamed.follow;

import android.graphics.Canvas;
import androidx.recyclerview.widget.RecyclerView;

/** Drifted decoration subclasses only reachable through DEX construction edges in tests. */
public final class DriftDecorations {
    public static class Home extends DriftPainter { }
    public static class Personal extends DriftPainter { }
    public static class Separator extends RecyclerView.ItemDecoration {
        @Override public void onDrawOver(Canvas canvas, RecyclerView parent, RecyclerView.State state) { }
    }
    /** Same painter parent as Personal: role ambiguity must stay missing, never guessed. */
    public static class SecondPersonal extends DriftPainter { }
}
