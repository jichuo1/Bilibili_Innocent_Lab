// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.runtime

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NoRootSupportStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.PublicationAuthorityStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class RuntimeAuditHardeningTest {

    @Test
    fun publicationAuthorityCommitFailureIsRecoverableTransientFault() {
        PublicationAuthorityStore.resetFaultStateForTest()
        try {
            val pkg = "com.example.module.recover"
            var failCommit = true
            val termsPrefs = ControllablePrefs(
                mutableMapOf(
                    UserTermsConsentStore.KEY_DECISION to UserTermsDecision.ACCEPTED.name,
                    UserTermsConsentStore.KEY_TERMS_VERSION to UserTermsConsentStore.CURRENT_TERMS_VERSION,
                    UserTermsConsentStore.KEY_CONSENT_REVISION to 12L
                ),
                onCommit = { !failCommit }
            )
            val bridgePrefs = ControllablePrefs(mutableMapOf())
            val prefsMap = mutableMapOf(
                UserTermsConsentStore.PREF_FILE to termsPrefs,
                "${pkg}_preferences" to bridgePrefs
            )
            val context = object : ContextWrapper(null) {
                override fun getApplicationContext(): Context = this
                override fun getPackageName(): String = pkg
                override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                    prefsMap.getOrPut(name) { ControllablePrefs(mutableMapOf()) }.instance
            }

            // Single commit() == false must mark recoverable transientStorageFault, never permanent storageFault.
            assertNull(PublicationAuthorityStore.current(context, userUnlocked = { true }, storageProbe = { true }))
            assertFalse(PublicationAuthorityStore.isStorageFaultedForTest())
            assertTrue(PublicationAuthorityStore.isTransientFaultedForTest())

            // Once storage commits succeed again, next read recovers automatically without process restart.
            failCommit = false
            val recovered = PublicationAuthorityStore.current(context, userUnlocked = { true }, storageProbe = { true })
            assertNotNull(recovered)
            assertEquals(UserTermsDecision.ACCEPTED, recovered?.decision)
            assertFalse(PublicationAuthorityStore.isTransientFaultedForTest())
            assertFalse(PublicationAuthorityStore.isStorageFaultedForTest())
        } finally {
            PublicationAuthorityStore.resetFaultStateForTest()
        }
    }

    @Test
    fun noRootSupportStoreHandlesNullApplicationContextWithoutNpe() {
        val prefs = ControllablePrefs(mutableMapOf("desired_enabled" to false))
        val contextWithNullApp = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context? = null
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = prefs.instance
        }
        assertTrue(NoRootSupportStore.setDesiredEnabled(contextWithNullApp, true))
        assertEquals(true, prefs.values["desired_enabled"])
    }

    @Test
    fun fairRunningMemoryRunOnMainWithBudgetReportsActualBlockOutcome() {
        assertTrue(
            FairRunningMemoryCoordinator.runOnMainWithBudget(
                isMainThread = { true },
                postToMain = { error("unexpected_post") }
            ) { }
        )
        assertFalse(
            FairRunningMemoryCoordinator.runOnMainWithBudget(
                isMainThread = { true },
                postToMain = { error("unexpected_post") }
            ) { error("trim_failed") }
        )
        assertTrue(
            FairRunningMemoryCoordinator.runOnMainWithBudget(
                isMainThread = { false },
                postToMain = { r -> r.run(); true }
            ) { }
        )
        assertFalse(
            FairRunningMemoryCoordinator.runOnMainWithBudget(
                isMainThread = { false },
                postToMain = { r -> r.run(); true }
            ) { error("posted_trim_failed") }
        )
        assertFalse(
            FairRunningMemoryCoordinator.runOnMainWithBudget(
                isMainThread = { false },
                postToMain = { false }
            ) { }
        )
    }

    private class ControllablePrefs(
        val values: MutableMap<String, Any?>,
        private val onCommit: () -> Boolean = { true }
    ) {
        val instance: SharedPreferences = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "edit" -> createEditor()
                "getAll" -> HashMap(values)
                "contains" -> values.containsKey(args?.get(0) as? String)
                "getString" -> (values[args?.get(0) as? String] as? String) ?: (args?.getOrNull(1) as? String)
                "getLong" -> (values[args?.get(0) as? String] as? Long) ?: (args?.getOrNull(1) as? Long ?: 0L)
                "getInt" -> (values[args?.get(0) as? String] as? Int) ?: (args?.getOrNull(1) as? Int ?: 0)
                "getBoolean" -> (values[args?.get(0) as? String] as? Boolean) ?: (args?.getOrNull(1) as? Boolean ?: false)
                else -> null
            }
        } as SharedPreferences

        private fun createEditor(): SharedPreferences.Editor {
            val puts = LinkedHashMap<String, Any?>()
            val removes = mutableListOf<String>()
            lateinit var editor: SharedPreferences.Editor
            editor = Proxy.newProxyInstance(
                SharedPreferences.Editor::class.java.classLoader,
                arrayOf(SharedPreferences.Editor::class.java)
            ) { _, method, args ->
                when (method.name) {
                    "putLong", "putInt", "putString", "putBoolean" -> {
                        puts[args!![0] as String] = args[1]
                        editor
                    }
                    "remove" -> {
                        removes += args!![0] as String
                        editor
                    }
                    "clear" -> {
                        values.clear()
                        editor
                    }
                    "apply" -> {
                        removes.forEach { values.remove(it) }
                        values.putAll(puts)
                        Unit
                    }
                    "commit" -> {
                        if (!onCommit()) {
                            false
                        } else {
                            removes.forEach { values.remove(it) }
                            values.putAll(puts)
                            true
                        }
                    }
                    else -> editor
                }
            } as SharedPreferences.Editor
            return editor
        }
    }
}
