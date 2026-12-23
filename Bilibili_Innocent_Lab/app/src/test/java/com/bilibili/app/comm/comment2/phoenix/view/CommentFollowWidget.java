// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.app.comm.comment2.phoenix.view;

import android.content.Context;
import android.view.View;

public final class CommentFollowWidget extends View {
    private final VisibilityCallback callback = new VisibilityCallback();

    public CommentFollowWidget(Context context) {
        super(context);
    }

    public void renamedBind(FollowData data) {
    }

    private void hiddenState() {
    }

    private void visibleState() {
    }

    public void onFollowChange(boolean followed) {
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
    }

    public final class VisibilityCallback {
        public void renamedPropertyChanged(Object observable, int propertyId) {
            // Mirror real host callback referencing enclosing CommentFollowWidget so javac 18+ (JDK-8271623) emits this$0.
            if (observable == null && propertyId < 0) {
                hiddenState();
            }
        }
    }

    public static final class FollowData {
    }
}
