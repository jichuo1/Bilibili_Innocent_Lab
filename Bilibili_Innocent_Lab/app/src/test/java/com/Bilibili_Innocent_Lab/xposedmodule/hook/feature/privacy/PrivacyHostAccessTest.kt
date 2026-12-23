// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.privacy

import org.junit.Assert.*
import org.junit.Test

class PrivacyHostAccessTest {
    open class MessageBase {
        fun toBuilder(): Builder = Builder()
        open fun label(): String = "parent"
    }
    class Message : MessageBase() { override fun label(): String = "child" }
    open class BuilderBase { fun build(): String = "serialized" }
    class Builder : BuilderBase() {
        var stamp = -1L
        fun setFts(value: Long): Builder { stamp = value; return this }
    }
    class Ambiguous {
        fun pick(value: CharSequence): String = value.toString()
        fun pick(value: java.io.Serializable): String = value.toString()
    }
    private val access = PrivacyHostAccess(javaClass.classLoader!!)

    fun generatedMessageAndBuilderMethodsMayBeDeclaredOnParents() {
        val builder = access.call(Message(), "toBuilder") as Builder
        assertSame(builder, access.call(builder, "setFts", 0L))
        assertEquals(0L, builder.stamp)
        assertEquals("serialized", access.call(builder, "build"))
        // Exercise the cached lookup as well.
        assertEquals("serialized", access.call(builder, "build"))
    }
    fun anOverrideIsNotMistakenForAnAmbiguousOverload() {
        assertEquals("child", access.call(Message(), "label"))
    }
    fun unrelatedApplicableOverloadsStillFailClosed() {
        assertTrue(runCatching { access.call(Ambiguous(), "pick", "value") }.isFailure)
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (PrivacyHostAccessTest) -> Unit) {
            val s = PrivacyHostAccessTest()
            block(s)
        }
        runIsolated { s -> s.generatedMessageAndBuilderMethodsMayBeDeclaredOnParents() }
        runIsolated { s -> s.anOverrideIsNotMistakenForAnAmbiguousOverload() }
        runIsolated { s -> s.unrelatedApplicableOverloadsStillFailClosed() }
    }
}
