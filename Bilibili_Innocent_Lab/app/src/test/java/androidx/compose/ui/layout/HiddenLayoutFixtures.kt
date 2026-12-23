// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

@file:JvmName("LayoutModifierKt")
package androidx.compose.ui.layout

import androidx.compose.ui.Modifier

interface Measurable { fun `measure-fixture`(constraints: Long): Placeable }
class Placeable(val width: Int, val height: Int)
interface MeasureScope {
    fun layout(width: Int, height: Int, lines: Map<Any, Any>, placement: (Any) -> Unit): MeasureResult
}
class MeasureResult(val width: Int, val height: Int, val placement: (Any) -> Unit)
class HiddenModifier(val source: Modifier, val measure: (MeasureScope, Measurable, Any) -> MeasureResult) : Modifier
fun layout(modifier: Modifier, measure: (MeasureScope, Measurable, Any) -> MeasureResult): Modifier = HiddenModifier(modifier, measure)
