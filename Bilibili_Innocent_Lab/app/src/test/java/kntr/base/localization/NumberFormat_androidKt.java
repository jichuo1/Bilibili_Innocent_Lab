// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package kntr.base.localization;

public final class NumberFormat_androidKt {
    private NumberFormat_androidKt() {}

    public static String format(Long value) {
        return String.valueOf(value);
    }

    public static String format(String value) {
        return value;
    }

    public static String formatNumber(long value, String suffix) {
        return value + suffix;
    }

    public static String format$default(Long value, String suffix, int mask, Object marker) {
        return String.valueOf(value);
    }

    public static String format(Double value) {
        return String.valueOf(value);
    }

    public static int formatNumber(int value) {
        return value;
    }
}
