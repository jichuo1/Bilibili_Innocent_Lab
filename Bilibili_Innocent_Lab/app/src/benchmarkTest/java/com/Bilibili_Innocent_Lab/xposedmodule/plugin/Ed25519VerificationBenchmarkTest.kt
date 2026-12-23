// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.Ed25519PureVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Locale

/** Run testDebugUnitTest --rerun --tests '*Ed25519VerificationBenchmarkTest' -PinnocentLab.ed25519Benchmark=true. */
class Ed25519VerificationBenchmarkTest {
    @Test
    fun pureVerifierLatency() {
        val keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val encodedPublicKey = keyPair.public.encoded
        assertEquals(44, encodedPublicKey.size)
        val rawPublicKey = encodedPublicKey.copyOfRange(12, 44)
        val message = "bilp-ed25519-manifest-digest-v1".toByteArray(Charsets.UTF_8)
        val signature = Signature.getInstance("Ed25519").run {
            initSign(keyPair.private)
            update(message)
            sign()
        }

        val warmupIterations = 30
        repeat(warmupIterations) {
            assertTrue(Ed25519PureVerifier.verify(rawPublicKey, message, signature))
        }
        val samplesNs = LongArray(100) {
            val startedNs = System.nanoTime()
            val verified = Ed25519PureVerifier.verify(rawPublicKey, message, signature)
            val elapsedNs = System.nanoTime() - startedNs
            assertTrue(verified)
            elapsedNs
        }
        samplesNs.sort()

        fun percentileMs(percent: Int): Double {
            val rank = (samplesNs.size * percent + 99) / 100
            return samplesNs[rank - 1] / 1_000_000.0
        }

        println(
            String.format(
                Locale.ROOT,
                "Ed25519 pure verification: warmup=%d samples=%d min=%.3f ms p50=%.3f ms p95=%.3f ms max=%.3f ms",
                warmupIterations,
                samplesNs.size,
                samplesNs.first() / 1_000_000.0,
                percentileMs(50),
                percentileMs(95),
                samplesNs.last() / 1_000_000.0,
            )
        )
    }
}
