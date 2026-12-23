// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.contract

import java.io.File
import java.lang.classfile.ClassFile
import java.lang.constant.ClassDesc
import java.lang.constant.ConstantDescs
import java.lang.constant.DirectMethodHandleDesc
import java.lang.constant.DynamicCallSiteDesc
import java.lang.constant.MethodHandleDesc
import java.lang.constant.MethodTypeDesc
import java.net.URLClassLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 共享模块（`:plugin-api`、`:core-settings-schema`、`:core-agent-protocol`）的
 * Android `minSdk 27` 字节码越界护栏契约（基于 JDK 25 JEP 484 `java.lang.classfile`）。
 */
class SharedJvmAndroidApiContractTest {

    @Test
    fun appBuildWiresSharedJvmAndroidApiGuardForAllPackagedJvmModules() {
        val appBuild = SourceContract.readRepoFile("app/build.gradle.kts")
        assertTrue(
            "app/build.gradle.kts must register verifySharedJvmAndroidApi task",
            appBuild.contains("register<VerifySharedJvmAndroidApiTask>(\n    \"verifySharedJvmAndroidApi\"\n)")
        )
        assertTrue(
            "app/build.gradle.kts must invoke BilJvmAndroidApiGuard.verifyFiles",
            appBuild.contains("BilJvmAndroidApiGuard.verifyFiles(")
        )
        for (module in listOf(":plugin-api", ":core-settings-schema", ":core-agent-protocol")) {
            assertTrue(
                "sharedJvmApiGuardJars must include $module",
                appBuild.contains("dependencies.add(sharedJvmApiGuardJars.name, project(\"$module\"))")
            )
        }
        assertTrue(
            "verifySharedJvmAndroidApi must guard assembleDebug, minifyReleaseWithR8, and testDebugUnitTest",
            appBuild.contains("it.name == \"assembleDebug\" || it.name == \"minifyReleaseWithR8\" || it.name == \"testDebugUnitTest\"") &&
                appBuild.contains("dependsOn(verifySharedJvmAndroidApi)")
        )

        val guardSource = SourceContract.readRepoFile(
            "build-logic/src/main/java/com/bilibili/innocentlab/buildlogic/BilJvmAndroidApiGuard.java"
        )
        assertTrue(
            "BilJvmAndroidApiGuard must parse bytecode with JDK 25 Class-File API (JEP 484)",
            guardSource.contains("import java.lang.classfile.ClassFile;") &&
                guardSource.contains("ClassFile.of().parse(classBytes)")
        )
    }

    @Test
    fun classFileGuardAcceptsApi27BytecodeAndRejectsForbiddenJdk9To25Apis() {
        val guard = loadGuardClass()
        val inspect = guard.getMethod("inspectClassBytes", ByteArray::class.java, String::class.java)

        // 1. Android minSdk 27 原生支持的 API（java.time、ArrayDeque.removeFirst、Paths.get、Optional.orElseThrow(Supplier)）必须零误报。
        val safeBytes = synthesizeMethod("test.SafeApi27Probe") { code ->
            code.invokestatic(
                ClassDesc.of("java.time.Instant"),
                "now",
                MethodTypeDesc.of(ClassDesc.of("java.time.Instant"))
            )
            code.pop()
            code.aconst_null()
            code.invokevirtual(
                ClassDesc.of("java.util.ArrayDeque"),
                "removeFirst",
                MethodTypeDesc.of(ConstantDescs.CD_Object)
            )
            code.pop()
            code.aconst_null()
            code.aconst_null()
            code.invokestatic(
                ClassDesc.of("java.nio.file.Paths"),
                "get",
                MethodTypeDesc.of(
                    ClassDesc.of("java.nio.file.Path"),
                    ConstantDescs.CD_String,
                    ConstantDescs.CD_String.arrayType()
                )
            )
            code.pop()
            code.aconst_null()
            code.aconst_null()
            code.invokevirtual(
                ClassDesc.of("java.util.Optional"),
                "orElseThrow",
                MethodTypeDesc.of(ConstantDescs.CD_Object, ClassDesc.of("java.util.function.Supplier"))
            )
            code.pop()
            code.return_()
        }
        val safeViolations = inspect.invoke(null, safeBytes, "SafeApi27Probe.class") as List<*>
        assertEquals("API 27 safe bytecode must report zero violations: $safeViolations", 0, safeViolations.size)

        // 2. 典型高版本 JDK 9-25 陷阱必须全部检出（含 SequencedCollection List.removeFirst 与方法引用 BootstrapMethods）。
        val cases = listOf(
            "java/util/List#of" to synthesizeMethod("test.ListOfProbe") { code ->
                code.invokestatic(
                    ClassDesc.of("java.util.List"),
                    "of",
                    MethodTypeDesc.of(ClassDesc.of("java.util.List"))
                )
                code.pop()
                code.return_()
            },
            "java/lang/String#isBlank" to synthesizeMethod("test.StringBlankProbe") { code ->
                code.aconst_null()
                code.invokevirtual(
                    ClassDesc.of("java.lang.String"),
                    "isBlank",
                    MethodTypeDesc.of(ConstantDescs.CD_boolean)
                )
                code.pop()
                code.return_()
            },
            "java/util/List#removeFirst" to synthesizeMethod("test.SequencedListProbe") { code ->
                code.aconst_null()
                code.invokeinterface(
                    ClassDesc.of("java.util.List"),
                    "removeFirst",
                    MethodTypeDesc.of(ConstantDescs.CD_Object)
                )
                code.pop()
                code.return_()
            },
            "java/io/InputStream#readAllBytes" to synthesizeMethod("test.InputStreamProbe") { code ->
                code.aconst_null()
                code.invokevirtual(
                    ClassDesc.of("java.io.InputStream"),
                    "readAllBytes",
                    MethodTypeDesc.of(ConstantDescs.CD_byte.arrayType())
                )
                code.pop()
                code.return_()
            },
            "java/util/HexFormat" to synthesizeMethod("test.HexFormatProbe") { code ->
                code.invokestatic(
                    ClassDesc.of("java.util.HexFormat"),
                    "of",
                    MethodTypeDesc.of(ClassDesc.of("java.util.HexFormat"))
                )
                code.pop()
                code.return_()
            },
            "java/lang/ScopedValue" to synthesizeMethod("test.ScopedValueProbe") { code ->
                code.invokestatic(
                    ClassDesc.of("java.lang.ScopedValue"),
                    "newInstance",
                    MethodTypeDesc.of(ClassDesc.of("java.lang.ScopedValue"))
                )
                code.pop()
                code.return_()
            },
            "javax/crypto/KDF" to synthesizeMethod("test.KdfProbe") { code ->
                code.aconst_null()
                code.invokestatic(
                    ClassDesc.of("javax.crypto.KDF"),
                    "getInstance",
                    MethodTypeDesc.of(ClassDesc.of("javax.crypto.KDF"), ConstantDescs.CD_String)
                )
                code.pop()
                code.return_()
            },
            "java/lang/String#isBlank" to synthesizeMethod("test.MethodRefBootstrapProbe") { code ->
                val bsm = ConstantDescs.ofCallsiteBootstrap(
                    ClassDesc.of("java.lang.invoke.LambdaMetafactory"),
                    "metafactory",
                    ConstantDescs.CD_CallSite,
                    ConstantDescs.CD_MethodType,
                    ConstantDescs.CD_MethodHandle,
                    ConstantDescs.CD_MethodType
                )
                val predicateSig = MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_Object)
                val targetSig = MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_String)
                val targetHandle = MethodHandleDesc.ofMethod(
                    DirectMethodHandleDesc.Kind.VIRTUAL,
                    ConstantDescs.CD_String,
                    "isBlank",
                    MethodTypeDesc.of(ConstantDescs.CD_boolean)
                )
                code.invokedynamic(
                    DynamicCallSiteDesc.of(
                        bsm,
                        "test",
                        MethodTypeDesc.of(ClassDesc.of("java.util.function.Predicate")),
                        predicateSig,
                        targetHandle,
                        targetSig
                    )
                )
                code.pop()
                code.return_()
            }
        )

        for ((expectedToken, bytecode) in cases) {
            val violations = inspect.invoke(null, bytecode, "probe.class") as List<*>
            assertTrue(
                "Expected violation containing '$expectedToken', got: $violations",
                violations.any { it.toString().contains(expectedToken) }
            )
        }
    }

    @Test
    fun packagedSharedJvmModulesContainZeroAndroidMinSdk27ApiViolations() {
        val guard = loadGuardClass()
        val verifyJarOrDir = guard.getMethod("verifyJarOrDirectory", File::class.java, String::class.java)
        val root = SourceContract.projectRoot()
        for (module in listOf("plugin-api", "core-settings-schema", "core-agent-protocol")) {
            val jar = File(root, "$module/build/libs/$module.jar")
            val kotlinClasses = File(root, "$module/build/classes/kotlin/main")
            val target = when {
                jar.isFile -> jar
                kotlinClasses.isDirectory -> kotlinClasses
                else -> error("Expected compiled outputs for :$module under ${root.absolutePath}/$module/build")
            }
            val scanned = verifyJarOrDir.invoke(null, target, ":$module") as Int
            assertTrue("Expected at least one compiled class in :$module", scanned > 0)
        }
    }

    private fun synthesizeMethod(
        binaryClassName: String,
        body: (java.lang.classfile.CodeBuilder) -> Unit
    ): ByteArray = ClassFile.of().build(ClassDesc.of(binaryClassName)) { cb ->
        cb.withMethodBody(
            "probe",
            MethodTypeDesc.of(ConstantDescs.CD_void),
            ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC,
            body
        )
    }

    private fun loadGuardClass(): Class<*> {
        val root = SourceContract.projectRoot()
        val candidates = listOf(
            File(root, "build-logic/build/classes/java/main"),
            File(root, "build-logic/build/libs/build-logic.jar")
        ).filter { it.exists() }
        assertTrue(
            "Expected compiled build-logic outputs under ${root.absolutePath}/build-logic/build",
            candidates.isNotEmpty()
        )
        val loader = URLClassLoader(candidates.map { it.toURI().toURL() }.toTypedArray(), javaClass.classLoader)
        return Class.forName("com.bilibili.innocentlab.buildlogic.BilJvmAndroidApiGuard", true, loader)
    }
}
