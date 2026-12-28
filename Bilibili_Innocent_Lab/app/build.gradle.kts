import com.android.build.api.artifact.SingleArtifact
import org.gradle.kotlin.dsl.withGroovyBuilder
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.compile.JavaCompile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.TaskAction
import org.gradle.process.CommandLineArgumentProvider
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

plugins {
    alias(libs.plugins.android.application)
    id("com.bilibili.innocentlab.elf16kb")
}

// P2-07 opt-in: Baseline Profile / Macrobenchmark tooling for the module's own app UI. Default builds
// never apply the plugin or evaluate its extension; generation is always an explicit device-only task.
val baselineProfileTooling = providers.gradleProperty("innocentLab.baselineProfile").orNull == "true"
if (baselineProfileTooling) {
    apply(plugin = "androidx.baselineprofile")
    extensions.getByName("baselineProfile").withGroovyBuilder {
        setProperty("automaticGenerationDuringBuild", false)
        setProperty("saveInSrc", true)
        setProperty("baselineProfileOutputDir", "baselineProfiles")
        setProperty("dexLayoutOptimization", true)
    }
    dependencies.add("baselineProfile", project(":baselineprofile"))
}

/** ELF64 16KB / ELF32 4KB page-size and ZIP STORED LFH alignment verifier delegated to build-logic (Configuration Cache safe). */
object MediaElf16KbCheck {
    fun verifyElf64PageAlignment(bytes: ByteArray, label: String) =
        com.bilibili.innocentlab.buildlogic.BilMediaElf16KbCheck.verifyElf64PageAlignment(bytes, label)

    fun verifyElf32PageAlignment(bytes: ByteArray, label: String) =
        com.bilibili.innocentlab.buildlogic.BilMediaElf16KbCheck.verifyElf32PageAlignment(bytes, label)

    fun verifyApk16KbAlignment(apk: File, expectedStoredSos: Set<String>) =
        com.bilibili.innocentlab.buildlogic.BilMediaElf16KbCheck.verifyApk16KbAlignment(apk, expectedStoredSos)

    fun verifyApk4KbAlignment(apk: File, expectedStoredSos: Set<String>) =
        com.bilibili.innocentlab.buildlogic.BilMediaElf16KbCheck.verifyApk4KbAlignment(apk, expectedStoredSos)
}

/** Keep the source archives lazy, tracked, and independent of the build-script instance at execution. */
abstract class LumenContractJvmArguments : CommandLineArgumentProvider {
    @get:Classpath abstract val sources: ConfigurableFileCollection
    override fun asArguments(): Iterable<String> = listOf("-DinnocentLab.lumenSources=${sources.asPath}")
}

/** Guard the built APK itself: core `:app` must carry zero optional plugin native libs, weights, or DEX bindings. */
abstract class VerifyMediaApk : DefaultTask() {
    @get:InputDirectory @get:org.gradle.api.tasks.PathSensitive(PathSensitivity.RELATIVE)
    abstract val apkDirectory: DirectoryProperty
    @get:Input
    abstract val requireDanmakuWire: Property<Boolean>

    @TaskAction fun verify() {
        val apks = apkDirectory.get().asFile.walkTopDown().filter { it.isFile && it.extension == "apk" }.toList()
        check(apks.isNotEmpty()) { "Media packaging check found no APK" }
        val requireWire = requireDanmakuWire.getOrElse(false)
        val forbiddenDexDescriptors = listOf(
            "Lai/onnxruntime/",
            "Lio/github/jichuo1/meguviz/media/",
            "Lcom/Bilibili_Innocent_Lab/xposedmodule/hook/feature/visual/AutoSrClsNative;",
            "Lcom/Bilibili_Innocent_Lab/xposedmodule/hook/feature/visual/AutoSrSceneClassifier;",
            "Lcom/bilab/plugin/visual/srcls/"
        )
        for (apk in apks) {
            val arm64Sos = mutableSetOf<String>()
            val armeabiSos = mutableSetOf<String>()
            ZipFile(apk).use { zip ->
                val unsafeZipEntries = zip.entries().asSequence().map { it.name }.filter { name ->
                    name.startsWith("/") || name.contains('\\') || name.split('/').any { it == ".." }
                }.toList()
                check(unsafeZipEntries.isEmpty()) {
                    "Unsafe absolute or traversal ZIP entry in ${apk.name}: $unsafeZipEntries"
                }

                val requiredMetadataEntries = listOf(
                    "META-INF/xposed/java_init.list",
                    "META-INF/xposed/module.prop",
                    "META-INF/xposed/scope.list",
                    "org/commonmark/internal/util/entities.properties",
                    "kotlin/kotlin.kotlin_builtins"
                )
                val missingMetadata = requiredMetadataEntries.filter { path ->
                    val entry = zip.getEntry(path)
                    entry == null || entry.isDirectory || entry.size <= 0L
                }
                check(missingMetadata.isEmpty()) {
                    "Required runtime metadata missing or empty in ${apk.name}: $missingMetadata"
                }

                val hasBundledLicenseAsset = zip.entries().asSequence().any { entry ->
                    !entry.isDirectory &&
                        entry.size > 0L &&
                        entry.name.startsWith("assets/") &&
                        (entry.name.contains("LICENSE", ignoreCase = true) || entry.name.contains("NOTICE", ignoreCase = true))
                }
                check(hasBundledLicenseAsset) {
                    "Expected at least one non-empty LICENSE/NOTICE file under assets/ in ${apk.name}"
                }

                val forbidden = zip.entries().asSequence().filter { entry ->
                    entry.name.endsWith("/libonnxruntime.so") ||
                        entry.name.endsWith("/libonnxruntime4j_jni.so") ||
                        entry.name.endsWith("/libmeguviz_media_rife_ncnn.so") ||
                        entry.name.endsWith("/libmeguviz_qcom_motion.so") ||
                        entry.name.endsWith("/libbil_frame_window.so") ||
                        entry.name.endsWith("/libinnocent_visual_sr_cls.so") ||
                        entry.name.endsWith("/libbil_visual_sr_cls.so") ||
                        (entry.name.startsWith("assets/native-packing/") && entry.name.endsWith("/VisionTool.zip")) ||
                        entry.name.endsWith(".onnx") ||
                        entry.name.substringAfterLast('/') in setOf("flownet.param", "flownet.bin", "auto_cls_weights.bin")
                }.map { it.name }.toList()
                check(forbidden.isEmpty()) { "Optional plugin payload leaked into core APK: $forbidden" }

                val dexLeaks = mutableListOf<String>()
                val apkDexFiles = mutableListOf<ByteArray>()
                for (entry in zip.entries().asSequence()) {
                    if (!entry.isDirectory && entry.name.matches(Regex("""classes\d*\.dex"""))) {
                        val dexBytes = zip.getInputStream(entry).use { it.readAllBytes() }
                        apkDexFiles += dexBytes
                        val dexAscii = dexBytes.toString(Charsets.ISO_8859_1)
                        for (marker in forbiddenDexDescriptors) {
                            if (dexAscii.contains(marker)) {
                                dexLeaks += "${entry.name}:$marker"
                            }
                        }
                    }
                }
                check(dexLeaks.isEmpty()) { "Media plugin Java/JNI classes leaked into core APK DEX: $dexLeaks" }
                com.bilibili.innocentlab.buildlogic.BilDexClassDefCheck.verifyPluginRuntimeAbi(
                    apkDexFiles,
                    apk.name
                )

                val abis = zip.entries().asSequence().map { it.name }.filter { it.startsWith("lib/") && it.endsWith(".so") }
                    .map { it.substringAfter("lib/").substringBefore('/') }.toSet()
                if (requireWire) {
                    check(abis.isNotEmpty() && abis.all { (zip.getEntry("lib/$it/libinnocent_danmaku_wire.so")?.size ?: 0L) > 0 }) {
                        "Danmaku wire library missing for a packaged ABI in release build: $abis"
                    }
                }
                val arm64Entries = zip.entries().asSequence().filter { entry ->
                    !entry.isDirectory && entry.name.startsWith("lib/arm64-v8a/") && entry.name.endsWith(".so")
                }.toList()
                check(arm64Entries.isNotEmpty()) { "Missing arm64-v8a native libraries in ${apk.name}" }
                for (entry in arm64Entries) {
                    check(entry.method == ZipEntry.STORED) {
                        "${entry.name} in ${apk.name} must be STORED for 16KB page alignment"
                    }
                    check(entry.size > 0 && entry.size == entry.compressedSize) {
                        "${entry.name} in ${apk.name} has compressed size mismatch"
                    }
                    val soBytes = zip.getInputStream(entry).use { it.readAllBytes() }
                    MediaElf16KbCheck.verifyElf64PageAlignment(soBytes, "${apk.name}:${entry.name}")
                    arm64Sos += entry.name
                }
                val armeabiEntries = zip.entries().asSequence().filter { entry ->
                    !entry.isDirectory && entry.name.startsWith("lib/armeabi-v7a/") && entry.name.endsWith(".so")
                }.toList()
                for (entry in armeabiEntries) {
                    check(entry.method == ZipEntry.STORED) {
                        "${entry.name} in ${apk.name} must be STORED"
                    }
                    check(entry.size > 0 && entry.size == entry.compressedSize) {
                        "${entry.name} in ${apk.name} has compressed size mismatch"
                    }
                    val soBytes = zip.getInputStream(entry).use { it.readAllBytes() }
                    MediaElf16KbCheck.verifyElf32PageAlignment(soBytes, "${apk.name}:${entry.name}")
                    armeabiSos += entry.name
                }
                logger.lifecycle("Core media-slim packaging verified: ${apk.name} (${apk.length()} bytes), abis=$abis, 16KB verified for ${arm64Sos.size} arm64-v8a .so(s), 4KB verified for ${armeabiSos.size} armeabi-v7a .so(s)")
            }
            MediaElf16KbCheck.verifyApk16KbAlignment(apk, arm64Sos)
            if (armeabiSos.isNotEmpty()) {
                MediaElf16KbCheck.verifyApk4KbAlignment(apk, armeabiSos)
            }
        }
    }
}

/** Guard release R8 DEX outputs so bridged `:plugin-api` and `kotlin.*` contracts stay intact. */
abstract class VerifyPluginRuntimeAbiDexTask : DefaultTask() {
    @get:org.gradle.api.tasks.InputFiles
    @get:org.gradle.api.tasks.PathSensitive(PathSensitivity.RELATIVE)
    abstract val dexInputs: ConfigurableFileCollection

    @TaskAction
    fun verify() {
        val dexBytes = dexInputs.files.asSequence()
            .flatMap { root -> if (root.isDirectory) root.walkTopDown() else sequenceOf(root) }
            .filter { it.isFile && it.extension.equals("dex", ignoreCase = true) }
            .sortedBy { it.name }
            .map { it.readBytes() }
            .toList()
        com.bilibili.innocentlab.buildlogic.BilDexClassDefCheck.verifyPluginRuntimeAbi(
            dexBytes,
            "minifyReleaseWithR8"
        )
    }
}

/** Guard pure-JVM shared modules against JDK 9-25 APIs missing on Android minSdk 27 (no coreLibraryDesugaring). */
abstract class VerifySharedJvmAndroidApiTask : DefaultTask() {
    @get:Classpath
    abstract val moduleJars: ConfigurableFileCollection

    @get:org.gradle.api.tasks.OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val jars = moduleJars.files.sortedBy { it.name }
        val scanned = com.bilibili.innocentlab.buildlogic.BilJvmAndroidApiGuard.verifyFiles(
            jars,
            "shared-jvm-modules"
        )
        val out = reportFile.get().asFile
        out.parentFile?.mkdirs()
        out.writeText("verified_jars=${jars.size}\nscanned_classes=$scanned\n")
        logger.lifecycle("Shared JVM Android minSdk 27 API guard verified $scanned class(es) across ${jars.size} module jar(s)")
    }
}

val releaseVersionNameOverride = providers.gradleProperty("innocentLab.releaseVersionName")
    .orNull
    ?.trim()
    ?.takeIf { it.isNotEmpty() }

fun releaseSigningValue(gradleProperty: String, environmentVariable: String): String? =
    providers.gradleProperty(gradleProperty)
        .orElse(providers.environmentVariable(environmentVariable))
        .orNull
        ?.takeIf { it.isNotEmpty() }

val releaseSigningStoreFile = releaseSigningValue(
    gradleProperty = "innocentLab.signing.storeFile",
    environmentVariable = "INNOCENT_LAB_SIGNING_STORE_FILE"
)
val releaseSigningStorePassword = releaseSigningValue(
    gradleProperty = "innocentLab.signing.storePassword",
    environmentVariable = "INNOCENT_LAB_SIGNING_STORE_PASSWORD"
)
val releaseSigningKeyAlias = releaseSigningValue(
    gradleProperty = "innocentLab.signing.keyAlias",
    environmentVariable = "INNOCENT_LAB_SIGNING_KEY_ALIAS"
)
val releaseSigningKeyPassword = releaseSigningValue(
    gradleProperty = "innocentLab.signing.keyPassword",
    environmentVariable = "INNOCENT_LAB_SIGNING_KEY_PASSWORD"
)
val releaseSigningValues = listOf(
    releaseSigningStoreFile,
    releaseSigningStorePassword,
    releaseSigningKeyAlias,
    releaseSigningKeyPassword
)
val hasAnyReleaseSigningValue = releaseSigningValues.any { it != null }
val hasCompleteReleaseSigningValues = releaseSigningValues.all { it != null }

if (hasAnyReleaseSigningValue && !hasCompleteReleaseSigningValues) {
    throw GradleException(
        "Incomplete release signing configuration. Provide storeFile, storePassword, " +
            "keyAlias and keyPassword together."
    )
}

val releaseSigningStore = releaseSigningStoreFile?.let(project::file)
if (hasCompleteReleaseSigningValues && releaseSigningStore?.isFile != true) {
    throw GradleException("Release signing keystore does not exist: $releaseSigningStore")
}

val requestedTaskNames = gradle.startParameter.taskNames.map { it.substringAfterLast(':') }
val fastLintRequested = requestedTaskNames.contains("lintFast")
val fastLintCompanionTasks = setOf("lintFast", "assembleDebug", "assembleDebugAndroidTest", "testDebugUnitTest")
val fullVerificationRequested = requestedTaskNames.any { it !in fastLintCompanionTasks }
if (fastLintRequested && fullVerificationRequested) {
    throw GradleException("Run lintFast separately from full lint/check/build gates.")
}

tasks.register("lintFast") {
    group = "verification"
    description = "Runs debug lint with reports under reports/lint/fast; run separately from full gates."
    dependsOn("lintDebug")
}

val includeEd25519Benchmark = providers.gradleProperty("innocentLab.ed25519Benchmark").orNull == "true"

android {
    namespace = gropify.project.app.packageName
    compileSdk {
        version = release(gropify.project.android.compileSdk) {
            minorApiLevel = 2
        }
    }
    buildToolsVersion = "37.0.0"
    ndkVersion = "30.0.16248370"

    defaultConfig {
        // 构建期回退开关：-Pmeguviz.legacyLookup=true 时成员定位改走平台反射。
        buildConfigField("boolean", "MEGUVIZ_LEGACY_LOOKUP",
            providers.gradleProperty("meguviz.legacyLookup").map { it.toBooleanStrict().toString() }.orElse("false").get())
        applicationId = gropify.project.app.packageName
        minSdk = gropify.project.android.minSdk
        targetSdk = gropify.project.android.targetSdk
        // CI Alpha 发布会显式传入下一个补丁的完整版本（如稳定 1.0.6 对应
        // 1.0.7-alpha.2）。普通本地构建仍使用 gradle.properties 中的稳定基础版本。
        versionName = releaseVersionNameOverride ?: gropify.project.app.versionName
        versionCode = gropify.project.app.versionCode
        // Manifest 声明的类与 activity-alias 使用 namespace，而不是 applicationId；embedded 变体
        // 追加包名后缀后两者不再相等，组件名必须继续按 namespace 构造。
        buildConfigField("String", "MODULE_CLASS_PACKAGE", "\"${gropify.project.app.packageName}\"")
        // 发布构建默认关闭集成模式；只有 CI 的 embedded 变体把它编译成 true。
        buildConfigField("boolean", "EMBEDDED_MODE_SUPPORTED", "false")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_static"
            }
        }
        ndk {
            // DexMeguviz 与插帧后端携带原生核心。当前模块 APK 保持 ARM 部署范围。
            // x86 模拟器上验证原生 DEX 查询时需要单独构建对应 ABI。
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }
    androidResources {
        // 与 res/xml/locales_config.xml（en / zh-CN / zh-Hant）对齐，同时保留 AppCompat/Material 的繁中变体，
        // 剔除依赖库带入的 80+ 种未用语言表（resources.arsc 为未压缩 STORED，Debug 约省 1.3 MiB / Release 约省 0.6 MiB）。
        localeFilters += listOf("en", "zh-rCN", "b+zh+Hant", "zh-rTW", "zh-rHK")
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.1.2"
            // Keep generated native/dependency paths below Windows' tool path limits, per checkout.
            val checkoutKey = MessageDigest.getInstance("SHA-256").digest(projectDir.canonicalPath.toByteArray())
                .take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
            buildStagingDirectory = File(gradle.gradleUserHomeDir, "caches/innocent-lab-native/$checkoutKey")
        }
    }
    val fixedReleaseSigning = if (hasCompleteReleaseSigningValues) {
        signingConfigs.create("fixedRelease") {
            storeFile = releaseSigningStore
            storePassword = releaseSigningStorePassword
            keyAlias = releaseSigningKeyAlias
            keyPassword = releaseSigningKeyPassword
            storeType = "PKCS12"
        }
    } else {
        null
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "STARTUP_TRACE", providers.gradleProperty("innocentLab.startupTrace")
                .map { it.toBooleanStrict().toString() }.getOrElse("false"))
        }
        release {
            buildConfigField("boolean", "STARTUP_TRACE", "false")
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = fixedReleaseSigning
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // 面向内测群的集成模式构建：与 release 同形态、同发布签名，仅追加包名后缀并打开 flag。
        // 包名不同使它可以与正式模块并存；签名相同使被同一密钥重签的宿主仍能通过 signature 权限校验。
        create("embedded") {
            initWith(getByName("release"))
            applicationIdSuffix = ".embedded"
            signingConfig = fixedReleaseSigning
            // AAR 依赖只有 debug/release 变体，自定义构建类型必须显式声明回退目标。
            matchingFallbacks += listOf("release")
            buildConfigField("boolean", "EMBEDDED_MODE_SUPPORTED", "true")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_25
        targetCompatibility = JavaVersion.VERSION_25
    }
    buildFeatures {
        aidl = true
        buildConfig = true
        viewBinding = false
    }
    lint {
        checkReleaseBuilds = false
        checkTestSources = false
        ignoreTestSources = true
        checkDependencies = false
        // 通信回退使用签名级 API 与稳定的隐藏接收器标志，调用点有异常兜底；
        // 仅基线化当前已审阅的 3 个位置，新增 Lint Error 仍必须阻断构建。
        baseline = file("lint-baseline.xml")
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }

    sourceSets {
        getByName("test") {
            // 源码契约测试（读取生产源码文本的"护栏"）独立成目录，与行为测试编进同一个
            // 单测任务；分层运行与反向查询见下方 innocentLab.testLayer / contractsFor。
            kotlin.directories.add("src/contractTest/java")
            // 需外部 pinned ONNX/AAR 离线验证时才挂载手动测试源码，避免常规 CI/本地默认跳过。
            val includeManualAudioArtifacts =
                providers.gradleProperty("innocentLab.audioArtifactsTest").orNull == "true" ||
                    providers.environmentVariable("BIL_AUDIO_ARTIFACTS").isPresent
            if (includeManualAudioArtifacts) {
                kotlin.directories.add("src/manualTest/java")
            }
            if (includeEd25519Benchmark) {
                kotlin.directories.add("src/benchmarkTest/java")
            }
        }
    }
}

androidComponents.onVariants { variant ->
    // Keep the existing verification task name for CI and local callers.
    val mediaPackaging = tasks.register<VerifyMediaApk>("verify${variant.name.replaceFirstChar { it.uppercase() }}AudioApk") {
        apkDirectory.set(variant.artifacts.get(SingleArtifact.APK))
        requireDanmakuWire.set(variant.buildType == "release" || variant.buildType == "embedded")
    }
    tasks.matching { it.name == "assemble${variant.name.replaceFirstChar { it.uppercase() }}" }.configureEach {
        finalizedBy(mediaPackaging)
    }
}

val verifyReleasePluginRuntimeAbi = tasks.register<VerifyPluginRuntimeAbiDexTask>(
    "verifyReleasePluginRuntimeAbi"
) {
    dexInputs.from(tasks.matching { it.name == "minifyReleaseWithR8" })
}
tasks.matching { it.name == "minifyReleaseWithR8" }.configureEach {
    finalizedBy(verifyReleasePluginRuntimeAbi)
}

val sharedJvmApiGuardJars = configurations.create("sharedJvmApiGuardJars") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies.add(sharedJvmApiGuardJars.name, project(":plugin-api"))
dependencies.add(sharedJvmApiGuardJars.name, project(":core-settings-schema"))
dependencies.add(sharedJvmApiGuardJars.name, project(":core-agent-protocol"))

val verifySharedJvmAndroidApi = tasks.register<VerifySharedJvmAndroidApiTask>(
    "verifySharedJvmAndroidApi"
) {
    group = "verification"
    description = "Inspects compiled pure-JVM shared module jars via JDK 25 Class-File API against Android minSdk 27."
    moduleJars.from(sharedJvmApiGuardJars)
    reportFile.set(layout.buildDirectory.file("reports/shared-jvm-android-api.txt"))
}
tasks.matching {
    it.name == "assembleDebug" || it.name == "minifyReleaseWithR8" || it.name == "testDebugUnitTest"
}.configureEach {
    dependsOn(verifySharedJvmAndroidApi)
}

androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
    val lintProfile = if (fastLintRequested) "fast" else "full"
    val reportTaskName = if (fastLintRequested) "exportDebugFastLintReports" else "exportDebugFullLintReports"
    val exportReports = tasks.register<Sync>(reportTaskName) {
        from(variant.artifacts.get(SingleArtifact.LINT_HTML_REPORT))
        from(variant.artifacts.get(SingleArtifact.LINT_XML_REPORT))
        into(layout.buildDirectory.dir("reports/lint/$lintProfile"))
    }
    tasks.matching { it.name == "lintDebug" }.configureEach {
        finalizedBy(exportReports)
    }
}

// Contract sources must match the selected binary (official Maven or explicit local build).
val lumenContractSources = configurations.create("lumenContractSources") {
    isCanBeConsumed = false
    isTransitive = false
}
val localLumenSource = providers.gradleProperty("lumen.sourceDir").orNull?.let(rootProject::file)
for (library in listOf(libs.lumen.engine.get(), libs.lumen.motion.get())) {
    if (localLumenSource != null) {
        val artifact = library.module.name
        val sources = tasks.register<org.gradle.api.tasks.bundling.Zip>(
            "package${artifact.split('-').joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }}ContractSources"
        ) {
            from(localLumenSource.resolve("$artifact/src/main/java"))
            archiveFileName.set("$artifact-local-sources.jar")
            destinationDirectory.set(layout.buildDirectory.dir("lumen-contract-sources"))
        }
        dependencies.add(lumenContractSources.name, files(sources.flatMap { it.archiveFile }))
    } else {
        dependencies.add(lumenContractSources.name, mapOf(
            "group" to library.module.group,
            "name" to library.module.name,
            "version" to library.versionConstraint.requiredVersion,
            "classifier" to "sources",
            "ext" to "jar"
        ))
    }
}

val testLayer = providers.gradleProperty("innocentLab.testLayer").orNull?.trim()?.takeIf { it.isNotEmpty() }
if (testLayer != null && testLayer != "unit" && testLayer != "contract") {
    throw GradleException("innocentLab.testLayer must be 'unit' or 'contract', got '$testLayer'")
}

// 源码护栏与部分行为测试读取真实文件，必须把文本也计入 Test 缓存键；仅有测试 classpath 不足以
// 识别注释、配置或未改变字节码的源码修改。只允许公开生产输入，不包含构建输出、
// local.properties、签名文件、环境文件、C++/Rust/assets 等未读取目录。
val sourceContractInputs = files(
    fileTree("src/main") {
        include("java/**", "res/**", "resources/**", "AndroidManifest.xml")
        exclude("**/.mimosa/**", "bil_sr/**")
    },
    fileTree(rootDir.resolve("plugin-api/src/main")),
    fileTree(rootDir.resolve("core-settings-schema/src/main")),
    fileTree(rootDir.resolve("core-agent-protocol/src/main")),
    fileTree(rootDir.resolve("build-logic/src/main")),
    fileTree(rootDir) {
        include(
            "settings.gradle.kts",
            "app/build.gradle.kts",
            "app/proguard-rules.pro",
            "app/lint-baseline.xml",
            "plugin-api/build.gradle.kts",
            "core-settings-schema/build.gradle.kts",
            "core-agent-protocol/build.gradle.kts"
        )
    }
)
val unitDocInputs = files(
    fileTree(rootDir.parentFile) {
        include("docs/npatch-feature-matrix.tsv", "docs/npatch-embed-acceptance.md")
    }
)
// This optional generated projection is read by a JVM test in private checkouts. No secrets.
val projection = rootDir.parentFile.resolve("server/src/analytics/capability-catalog.json")
val projectionFiles = providers.provider { if (projection.isFile) listOf(projection) else emptyList<File>() }
val configuredTestMaxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
tasks.withType<Test>().configureEach {
    maxParallelForks = configuredTestMaxParallelForks
    maxHeapSize = "1024m"
    if (includeEd25519Benchmark && name == "testDebugUnitTest") {
        testLogging.showStandardStreams = true
    }
    inputs.files(unitDocInputs)
        .withPropertyName("unitDocInputs")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(projectionFiles)
        .withPropertyName("privateCapabilityProjection")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    if (testLayer != "unit") {
        jvmArgumentProviders.add(objects.newInstance(LumenContractJvmArguments::class.java).apply {
            sources.from(lumenContractSources)
        })
        inputs.files(sourceContractInputs, lumenContractSources)
            .withPropertyName("sourceContractInputs")
            .withPathSensitivity(PathSensitivity.RELATIVE)
    }
}

// 测试 Lint 模型由现有独立测试门禁覆盖。
tasks.matching {
    it.name.contains("Lint") && (it.name.contains("UnitTest") || it.name.contains("AndroidTest"))
}.configureEach {
    enabled = false
}

// ---- 测试分层 ----
// 行为测试（src/test/java）与源码契约测试（src/contractTest/java）共用 testDebugUnitTest。
// 不带属性时两层全跑；CI 完整门禁在一次 Gradle 调用中保留两层。
// 以下属性仅用于本地定向诊断：
//   -PinnocentLab.testLayer=unit      只跑行为测试
//   -PinnocentLab.testLayer=contract  只跑源码契约
val contractTestRoot: File = file("src/contractTest/java")

fun contractTestClassNames(): List<String> = contractTestRoot.walkTopDown()
    .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
    .flatMap { source ->
        val text = source.readText()
        if (!Regex("""@(?:org\.junit\.)?Test\b""").containsMatchIn(text)) return@flatMap emptySequence()
        val pkg = Regex("^package ([\\w.]+)", RegexOption.MULTILINE).find(text)?.groupValues?.get(1)
            ?: return@flatMap emptySequence()
        Regex("^(?:(?:internal|public|final|open)\\s+)*class (\\w+)", RegexOption.MULTILINE).findAll(text)
            .mapNotNull { match ->
                val name = match.groupValues[1]
                if (name.endsWith("Test")) "$pkg.$name" else null
            }
    }
    .toList()

if (testLayer != null) {
    val contractClasses = contractTestClassNames()
    if (contractClasses.isEmpty()) throw GradleException("No contract test classes found under $contractTestRoot")
    tasks.withType<Test>().configureEach {
        filter {
            isFailOnNoMatchingTests = true
            if (testLayer == "contract") contractClasses.forEach { includeTestsMatching(it) }
            else contractClasses.forEach { excludeTestsMatching(it) }
        }
    }
}

// ---- 契约反向查询 ----
// 改功能之前先查：哪些契约测试锚定了要改的文件/函数，一起同步。
//   ./gradlew :app:contractsFor -PinnocentLab.contractTarget=LiquidActivityRenderer.kt
//   ./gradlew :app:contractsFor -PinnocentLab.contractTarget=presentSizedModalDialog
//   ./gradlew :app:contractsFor -PinnocentLab.contractTarget=changed   （按 git 工作区改动）
tasks.register("contractsFor") {
    group = "verification"
    description = "Lists source-contract tests that reference the given production file or symbol."
    val target = providers.gradleProperty("innocentLab.contractTarget")
    val root = contractTestRoot
    val repoDir = rootDir.parentFile
    doLast {
        val requested = target.orNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw GradleException("Pass -PinnocentLab.contractTarget=<File.kt | symbol | changed>")
        val symbols = if (requested == "changed") {
            fun runGit(vararg args: String): List<String> {
                val process = ProcessBuilder("git", *args)
                    .directory(repoDir).redirectErrorStream(true).start()
                val output = process.inputStream.bufferedReader().readText()
                check(process.waitFor() == 0) { "Cannot inspect changed files: git ${args.joinToString(" ")} failed." }
                return output.lines()
            }
            val changed = runGit("diff", "--name-only", "HEAD") +
                runGit("ls-files", "--others", "--exclude-standard")
            changed.distinct()
                .filter { path ->
                    (path.contains("/src/main/") && (
                        path.endsWith(".kt") ||
                            path.endsWith(".java") ||
                            path.endsWith("AndroidManifest.xml") ||
                            path.endsWith("res/xml/locales_config.xml") ||
                            path.endsWith("res/raw/keep.xml")
                        )) ||
                        path.endsWith("app/build.gradle.kts")
                }
                .map { path ->
                    val name = path.substringAfterLast('/')
                    when {
                        name.endsWith(".kt") -> name.removeSuffix(".kt")
                        name.endsWith(".java") -> name.removeSuffix(".java")
                        else -> name
                    }
                }
        } else {
            requested.split(',').map { it.trim().substringAfterLast('/').removeSuffix(".kt") }.filter { it.isNotEmpty() }
        }
        if (symbols.isEmpty()) {
            println("No changed production Kotlin files.")
            return@doLast
        }
        // Read each contract once even when a change touches many production files.
        val contracts = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(root).invariantSeparatorsPath to it.readText() }.toList()
        for (symbol in symbols.distinct()) {
            val pattern = Regex("\\b" + Regex.escape(symbol) + "\\b")
            val hits = contracts.mapNotNull { (path, text) ->
                val count = pattern.findAll(text).count()
                if (count > 0) path to count else null
            }.sortedByDescending { it.second }
            println("== $symbol: ${hits.size} contract file(s)")
            hits.forEach { (path, count) -> println("   $count  $path") }
        }
    }
}

gradle.taskGraph.whenReady {
    if (!fastLintRequested && allTasks.any { it.project == project && it.name == "lintFast" }) {
        throw GradleException("Request lintFast by its full task name, not an abbreviation or aggregate task.")
    }
    val fixedSignedPackagingRequested = allTasks.any { task ->
        task.project == project &&
            // The opt-in profiling build types (P2-07) are debug-signed, profileable and never distributed.
            !(baselineProfileTooling && task.name.contains(Regex("(?i)benchmark|nonMinified"))) &&
            (
                task.name.matches(Regex("(?i)^(assemble|bundle|sign).*release.*$")) ||
                    task.name.matches(Regex("(?i)^(assemble|bundle|sign|package).*embedded.*$")) ||
                    task.name.equals("packageRelease", ignoreCase = true)
            )
    }
    if (fixedSignedPackagingRequested && !hasCompleteReleaseSigningValues) {
        throw GradleException(
            "Release and embedded packaging require the fixed signing identity. Configure the " +
                "INNOCENT_LAB_SIGNING_* environment variables or matching " +
                "innocentLab.signing.* Gradle properties."
        )
    }
}

tasks.withType<KotlinJvmCompile>().configureEach {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_25
        freeCompilerArgs.addAll(
            "-Xno-param-assertions",
            "-Xno-call-assertions",
            "-Xno-receiver-assertions"
            // 不要加 -Xbackend-threads：Kotlin 2.4.21 的并行代码生成存在数据竞争（CI 里出现过
            // ArrayList 下标越界，编译崩溃后靠重试才通过），输出的正确性无法保证，省下的十几秒不值得。
        )
    }
}

// Gradle 9 在部分受限 Windows 环境会因 Worker 的本地 AF_UNIX/loopback 通道
// 无法建立而中断 javac。显式使用当前 JDK 的命令行编译器，Linux CI 保持默认策略。
val windowsJavac = File(System.getProperty("java.home"), "bin/javac.exe")
if (
    System.getProperty("os.name").startsWith("Windows", ignoreCase = true) &&
    windowsJavac.isFile
) {
    tasks.withType<JavaCompile>().configureEach {
        options.isFork = true
        options.forkOptions.executable = windowsJavac.absolutePath
    }
}

dependencies {
    implementation(project(":plugin-api"))
    implementation(project(":core-settings-schema"))
    implementation(project(":core-agent-protocol"))
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    compileOnly(libs.libxposed.api)
    implementation(libs.libxposed.service)

    implementation(platform(libs.meguviz.bom))
    implementation(libs.meguviz.memory)

    // MeguvizHook：API 102 后端；框架 API 仍由运行时提供（compileOnly），不会进入 APK。
    implementation(libs.meguviz.hook.api)
    implementation(libs.meguviz.hook.core)
    implementation(libs.meguviz.hook.backend.libxposed)

    // MeguvizRef (https://github.com/jichuo1/MeguvizRef)
    implementation(libs.meguviz.ref.core)

    // 仅在后台版本适配缺点时启用；不进入 quickLocate 与 Hook 热路径。
    implementation(libs.dexmeguviz.android)
    implementation(libs.meguviz.hook.dex.bridge)

    // MeguvizUI (https://github.com/jichuo1/MeguvizUI)：设置页视图工厂与挂载会话。
    implementation(libs.meguviz.ui.core)
    // 设置页空闲分帧预建；仅主线程有界调度，不把 View 构造挪到后台。
    implementation(libs.meguviz.ui.prewarm)
    implementation(libs.meguviz.ui.android.bridge)

    // MeguvizAndroid 的运行时与窗口能力；下方约束统一传递使用的 AndroidX 稳定版本。
    implementation(libs.meguviz.android.runtime)
    implementation(libs.meguviz.android.window)
    implementation(libs.meguviz.drawable.android)
    constraints {
        implementation(libs.androidx.activity)
        implementation(libs.androidx.collection)
        implementation(libs.androidx.collection.jvm)
        implementation(libs.androidx.fragment)
        implementation(libs.androidx.tracing)
        implementation(libs.androidx.viewpager2)
        implementation(libs.androidx.viewpager)
    }

    // Material You / Monet 动态取色（GitHub: Kyant0/m3color，material-color-utilities 的 Java 端口）
    implementation(libs.m3color)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.recyclerview)
    implementation(libs.lumen.engine)
    implementation(libs.lumen.motion)
    implementation(libs.lumen.controls)

    implementation(libs.material)
    // GitHub Release body is Markdown; render it as bounded native Spannable content.
    implementation(libs.markwon.core)

    testImplementation(project(":host-test-fixtures"))
    testImplementation(libs.junit)
    // JVM 验证 Modern Hook 边界，生产 APK 仍由框架提供 API。
    testImplementation(libs.libxposed.api)
    testImplementation(libs.meguviz.hook.testing)
    // android.jar 的 org.json 是抛异常的 stub；单测需要真实实现解析 GitHub 响应。
    testImplementation(libs.test.org.json)
    // 设备上的 Hook 门面基准要实例化框架接口的替身；运行时由框架提供，测试包里自带一份。
    androidTestImplementation(libs.libxposed.api)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
}

abstract class ValidateBilpPackageTask : DefaultTask() {
    @get:InputFile
    @get:Optional
    abstract val bilpFile: RegularFileProperty

    @TaskAction
    fun validatePackage() {
        val file = bilpFile.orNull?.asFile
            ?: throw org.gradle.api.GradleException("Missing -Pbilp.file=<path> argument for validateBilpPackage")
        if (!file.isFile) {
            throw org.gradle.api.GradleException(".bilp package not found: ${file.absolutePath}")
        }
        val seenNames = LinkedHashSet<String>()
        val entriesBytes = LinkedHashMap<String, ByteArray>()
        var hasPayloads = false
        var hasDex = false
        ZipInputStream(file.inputStream().buffered()).use { zis ->
            var totalBytes = 0L
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name
                if (name.startsWith("/") || name.contains("\\") || name.split('/').any { it == ".." }) {
                    throw org.gradle.api.GradleException("Unsafe ZIP entry path in .bilp: $name")
                }
                if (!seenNames.add(name)) {
                    throw org.gradle.api.GradleException("Duplicate ZIP entry in .bilp: $name")
                }
                if (name.startsWith("com/bilab/plugin/api/")) {
                    throw org.gradle.api.GradleException(".bilp must NOT bundle com/bilab/plugin/api/ ($name)")
                }
                val lower = name.lowercase(Locale.ROOT)
                if (name.startsWith("payloads/")) {
                    hasPayloads = true
                    if (lower.endsWith(".apk") || lower.endsWith(".jar")) {
                        throw org.gradle.api.GradleException("Forbidden APK/JAR under payloads/: $name")
                    }
                }
                if (lower.endsWith(".dex")) {
                    hasDex = true
                }
                val capture = name == "manifest.json" ||
                    name == "META-INF/BILP_SIG.json" ||
                    name == "payload-index.json" ||
                    name == "settings_schema.json"
                val out = if (capture) ByteArrayOutputStream() else null
                val buf = ByteArray(16 * 1024)
                var entryBytes = 0L
                while (true) {
                    val read = zis.read(buf)
                    if (read < 0) break
                    if (read > 0) {
                        entryBytes += read
                        totalBytes += read
                        if (totalBytes > 256L * 1024L * 1024L) {
                            throw org.gradle.api.GradleException(".bilp total uncompressed size exceeds 256MiB")
                        }
                        if (capture) {
                            if (entryBytes > 512L * 1024L) {
                                throw org.gradle.api.GradleException("Metadata entry too large: $name")
                            }
                            out?.write(buf, 0, read)
                        }
                    }
                }
                if (capture && out != null) {
                    entriesBytes[name] = out.toByteArray()
                }
            }
        }
        val manifestBytes = entriesBytes["manifest.json"]
            ?: throw org.gradle.api.GradleException(".bilp missing required manifest.json")
        val manifestMap = groovy.json.JsonSlurper().parseText(manifestBytes.toString(Charsets.UTF_8)) as? Map<*, *>
            ?: throw org.gradle.api.GradleException("manifest.json must be a JSON object")
        val pluginId = (manifestMap["id"] as? String)?.trim().orEmpty()
        if (pluginId.isEmpty()) {
            throw org.gradle.api.GradleException("manifest.json missing non-blank id")
        }
        val versionCode = (manifestMap["versionCode"] as? Number)?.toInt() ?: 0
        if (versionCode <= 0) {
            throw org.gradle.api.GradleException("manifest.json versionCode must be positive")
        }
        val tier = (manifestMap["tier"] as? String)?.trim().orEmpty()
        if (tier != "DECLARATIVE_BUNDLE" && tier != "SIGNED_CODE") {
            throw org.gradle.api.GradleException("manifest.json invalid tier '$tier'")
        }
        if (tier == "SIGNED_CODE") {
            if (!entriesBytes.containsKey("META-INF/BILP_SIG.json")) {
                throw org.gradle.api.GradleException("SIGNED_CODE .bilp missing META-INF/BILP_SIG.json")
            }
            val entryClass = (manifestMap["entryClass"] as? String)?.trim().orEmpty()
            if (entryClass.isEmpty()) {
                throw org.gradle.api.GradleException("SIGNED_CODE .bilp missing entryClass")
            }
        }
        if (hasPayloads && !entriesBytes.containsKey("payload-index.json")) {
            throw org.gradle.api.GradleException(".bilp with payloads/ entries requires payload-index.json")
        }
        entriesBytes["payload-index.json"]?.let { rawIndex ->
            val idxObj = groovy.json.JsonSlurper().parseText(rawIndex.toString(Charsets.UTF_8)) as? Map<*, *>
                ?: throw org.gradle.api.GradleException("payload-index.json must be a JSON object")
            if (idxObj["entries"] !is List<*>) {
                throw org.gradle.api.GradleException("payload-index.json missing entries array")
            }
        }
        entriesBytes["settings_schema.json"]?.let { rawSchema ->
            val schemaObj = groovy.json.JsonSlurper().parseText(rawSchema.toString(Charsets.UTF_8)) as? Map<*, *>
                ?: throw org.gradle.api.GradleException("settings_schema.json must be a JSON object")
            val schemaId = (schemaObj["pluginId"] as? String)?.trim().orEmpty()
            if (schemaId != pluginId) {
                throw org.gradle.api.GradleException("settings_schema.json pluginId '$schemaId' != '$pluginId'")
            }
            val fields = schemaObj["fields"] as? List<*>
                ?: throw org.gradle.api.GradleException("settings_schema.json fields must be array")
            val expectedPrefix = "plg.$pluginId."
            for (item in fields) {
                val fieldMap = item as? Map<*, *> ?: continue
                val key = fieldMap["key"] as? String ?: ""
                if (!key.startsWith(expectedPrefix) || key.length <= expectedPrefix.length) {
                    throw org.gradle.api.GradleException("Setting key '$key' violates namespace '$expectedPrefix'")
                }
            }
        }
        logger.lifecycle("validateBilpPackage OK: $pluginId v$versionCode ($tier, dex=$hasDex, payloads=$hasPayloads, entries=${seenNames.size})")
    }
}

val bilpTaskBaseDir = layout.projectDirectory.asFile
tasks.register<ValidateBilpPackageTask>("validateBilpPackage") {
    group = "verification"
    description = "Validates a .bilp plugin archive passed via -Pbilp.file=<path>"
    bilpFile.set(
        layout.file(
            providers.gradleProperty("bilp.file").map { raw ->
                val f = File(raw)
                if (f.isAbsolute) f else File(bilpTaskBaseDir, raw)
            }
        )
    )
}
