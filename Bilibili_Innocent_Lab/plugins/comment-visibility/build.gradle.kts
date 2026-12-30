import com.bilibili.innocentlab.buildlogic.BilBilpPureDexSupport
import com.bilibili.innocentlab.buildlogic.BilDexClassDefCheck
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import java.io.File
import java.util.Base64
import java.util.Locale
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.library)
    id("com.bilibili.innocentlab.elf16kb")
}

android {
    namespace = "com.bilab.plugin.comment.visibility"
    compileSdk {
        version = release(providers.gradleProperty("project.android.compileSdk").get().toInt()) {
            minorApiLevel = 2
        }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        minSdk = providers.gradleProperty("project.android.minSdk").get().toInt()
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_25
        targetCompatibility = JavaVersion.VERSION_25
    }
}

tasks.withType<KotlinJvmCompile>().configureEach {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_25
        freeCompilerArgs.addAll(
            "-Xno-param-assertions",
            "-Xno-call-assertions",
            "-Xno-receiver-assertions"
        )
    }
}

dependencies {
    compileOnly(project(":plugin-api"))
    testImplementation(project(":plugin-api"))
    testImplementation(libs.junit)
}

abstract class PackageCommentVisibilityBilpTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val compiledClassesDirs: ConfigurableFileCollection

    @get:Classpath
    abstract val d8Libraries: ConfigurableFileCollection

    @get:Input
    abstract val sdkDirectoryPath: Property<String>

    @get:Input
    abstract val compileSdkLevel: Property<Int>

    @get:Input
    abstract val pluginVersionCode: Property<Int>

    @get:Input
    abstract val pluginVersionName: Property<String>

    @get:Input
    @get:Optional
    abstract val signKeyPem: Property<String>

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val signKeyFile: RegularFileProperty

    @get:Input
    abstract val signKeyId: Property<String>

    @get:Input
    abstract val signAlgorithm: Property<String>

    @get:Input
    @get:Optional
    abstract val signPublicKeySha256: Property<String>

    @get:Input
    abstract val ephemeralTestKey: Property<Boolean>

    @get:OutputFile
    abstract val outputBilp: RegularFileProperty

    @TaskAction
    fun buildPackage() {
        val sdkDir = File(sdkDirectoryPath.get())
        val d8Tool = BilBilpPureDexSupport.locateD8(sdkDir)
        val androidJar = BilBilpPureDexSupport.locateAndroidJar(sdkDir, compileSdkLevel.get())

        val workDir = temporaryDir.apply {
            deleteRecursively()
            mkdirs()
        }
        val entryClassesDir = File(workDir, "entry-classes").apply { mkdirs() }
        val runtimeClassesDir = File(workDir, "runtime-classes").apply { mkdirs() }
        val entryOutDir = File(workDir, "entry-dex").apply { mkdirs() }
        val runtimeOutDir = File(workDir, "runtime-dex").apply { mkdirs() }

        for (dir in compiledClassesDirs.files) {
            if (!dir.isDirectory) continue
            dir.walkTopDown().filter { it.isFile && it.extension == "class" }.forEach { cls ->
                val rel = cls.relativeTo(dir).invariantSeparatorsPath
                if (BilBilpPureDexSupport.isPluginApiClassFile(rel)) return@forEach
                val targetRoot = if (BilBilpPureDexSupport.isRootEntryClassFile(rel)) {
                    entryClassesDir
                } else {
                    runtimeClassesDir
                }
                val dst = File(targetRoot, rel)
                dst.parentFile?.mkdirs()
                cls.copyTo(dst, overwrite = true)
            }
        }

        val entryInputs = entryClassesDir.walkTopDown()
            .filter { it.isFile && it.extension == "class" }
            .sortedBy { it.invariantSeparatorsPath }
            .toList()
        val runtimeInputs = runtimeClassesDir.walkTopDown()
            .filter { it.isFile && it.extension == "class" }
            .sortedBy { it.invariantSeparatorsPath }
            .toList()
        val entryClassFile = File(entryClassesDir, "com/bilab/plugin/comment/visibility/CommentVisibilityPluginEntry.class")
        val factoryClassFile = File(runtimeClassesDir, "com/bilab/plugin/comment/visibility/CommentVisibilityPluginFactory.class")
        check(entryClassFile.isFile && entryInputs.isNotEmpty()) {
            "Missing CommentVisibilityPluginEntry.class for root DEX"
        }
        check(factoryClassFile.isFile && runtimeInputs.isNotEmpty()) {
            "Missing CommentVisibilityPluginFactory.class for runtime payload DEX"
        }

        val baseLibs = listOf(androidJar) + d8Libraries.files.filter { it.exists() }
        BilBilpPureDexSupport.runD8(d8Tool, baseLibs, entryInputs, entryOutDir)
        // Entry classes stay on --lib only so cross-shard references resolve without re-dexing into payload.
        BilBilpPureDexSupport.runD8(d8Tool, baseLibs + entryClassesDir, runtimeInputs, runtimeOutDir)

        val rootDexFile = File(entryOutDir, "classes.dex")
        val runtimeDexFile = File(runtimeOutDir, "classes.dex")
        check(rootDexFile.isFile) { "d8 produced no root classes.dex" }
        check(runtimeDexFile.isFile) { "d8 produced no capability runtime classes.dex" }
        val rootDex = rootDexFile.readBytes()
        val runtimeDex = runtimeDexFile.readBytes()
        check(rootDex.size <= MAX_ROOT_DEX_BYTES) { "Root classes.dex exceeds tiny entry budget: ${rootDex.size}" }
        BilBilpPureDexSupport.verifyCommentVisibilityDexLayout(rootDex, runtimeDex)

        val payloadSha = BilBilpPureDexSupport.sha256Hex(runtimeDex)
        val payloadIndexJson = """{"formatVersion":2,"entries":[{"path":"$PAYLOAD_DEX_PATH","capabilityId":"$CAPABILITY_EVIDENCE","kind":"DEX","size":${runtimeDex.size},"sha256":"$payloadSha"}]}"""
            .toByteArray(Charsets.UTF_8)

        val material = BilBilpPureDexSupport.resolveSigningMaterial(
            signKeyFile.orNull?.asFile,
            signKeyPem.orNull,
            signKeyId.get(),
            signAlgorithm.get(),
            signPublicKeySha256.orNull,
            ephemeralTestKey.get()
        )
        val vCode = pluginVersionCode.get()
        val vName = pluginVersionName.get()
        val pubSha = material.publicKeySha256.lowercase(Locale.ROOT)
        val manifestJson = """{"id":"$PLUGIN_ID","versionCode":$vCode,"versionName":"$vName","displayName":"评论可见性核验","tier":"SIGNED_CODE","minApiLevel":2,"maxApiLevel":2,"minHostVersionCode":1,"permissions":["L1_CONTENT_FILTER"],"entryClass":"$ENTRY_CLASS","publicKeySha256":"$pubSha","targetProcesses":["MAIN"],"requires":[{"capabilityId":"$CAPABILITY_EVIDENCE","minVersion":1,"maxVersion":1,"accessMode":"OBSERVE"}]}"""
            .toByteArray(Charsets.UTF_8)

        val entries = linkedMapOf<String, ByteArray>()
        entries["classes.dex"] = rootDex
        entries[PAYLOAD_DEX_PATH] = runtimeDex
        entries["payload-index.json"] = payloadIndexJson
        entries["settings_schema.json"] = SETTINGS_SCHEMA_JSON.toByteArray(Charsets.UTF_8)
        entries["manifest.json"] = manifestJson

        val signableDigest = BilBilpPureDexSupport.computeSignableDigest(entries)
        val sigEnvelope = BilBilpPureDexSupport.signEnvelope(material, signableDigest)
        entries["META-INF/BILP_SIG.json"] = sigEnvelope.toByteArray(Charsets.UTF_8)

        val target = outputBilp.get().asFile
        BilBilpPureDexSupport.writeDeterministicZip(target, entries)
        logger.lifecycle("Built signed pure-DEX .bilp v2 comment-visibility: ${target.absolutePath} (${target.length()} bytes)")
    }

    companion object {
        private const val PLUGIN_ID = "com.bilab.plugin.comment.visibility"
        private const val ENTRY_CLASS = "com.bilab.plugin.comment.visibility.CommentVisibilityPluginEntry"
        private const val CAPABILITY_EVIDENCE = "host.comment.visibility_evidence"
        private const val PAYLOAD_DEX_PATH = "payloads/host.comment.visibility_evidence/comment_visibility.dex"
        private const val MAX_ROOT_DEX_BYTES = 256 * 1024
        private const val SETTINGS_SCHEMA_JSON =
            """{"pluginId":"com.bilab.plugin.comment.visibility","schemaVersion":1,"fields":[{"type":"enum","key":"plg.com.bilab.plugin.comment.visibility.freshness","title":"证据有效期","description":"证据有效期：过期后只展示证据不足，不推断删除或仅自己可见；修改后重启生效（重启哔哩哔哩客户端后加载新设置）。本插件仅基于可观察证据给出保守结论，不提供虚假的公开可见核验承诺。","options":["1 分钟","5 分钟","15 分钟"],"defaultValue":"5 分钟","exportPolicy":"EXPORTABLE"},{"type":"bool","key":"plg.com.bilab.plugin.comment.visibility.auto_check_on_send","title":"发评后自动核验","description":"发送评论后等待约 2.5 秒自动发起无账号匿名核验，及时发现仅自己可见或发送被拒（修改后重启生效）。","defaultValue":true,"exportPolicy":"EXPORTABLE"},{"type":"enum","key":"plg.com.bilab.plugin.comment.visibility.recheck_delay","title":"延迟复查（防秋后算账）","description":"首次核验后延迟二次匿名复查，仅在状态从公开可见降级或恢复时提醒（修改后重启生效）。","options":["关闭","30 秒","60 秒","180 秒"],"defaultValue":"60 秒","exportPolicy":"EXPORTABLE"},{"type":"bool","key":"plg.com.bilab.plugin.comment.visibility.anonymous_fingerprint","title":"无登录匿名指纹（buvid3）","description":"通过公开指纹接口获取临时匿名设备标识以降低 -352 误拦；绝不携带主号 Cookie 或登录凭据（修改后重启生效）。","defaultValue":true,"exportPolicy":"EXPORTABLE"}]}"""
    }
}

abstract class ValidateCommentVisibilityBilpTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val bilpFile: RegularFileProperty

    @get:Input
    abstract val expectedVersionCode: Property<Int>

    @get:Input
    abstract val expectedVersionName: Property<String>

    @TaskAction
    fun validate() {
        val file = bilpFile.get().asFile
        check(file.isFile && file.length() > 0L) { "Missing .bilp output: ${file.absolutePath}" }
        check(file.length() <= MAX_PACKAGE_BYTES) {
            "Pure-DEX comment-visibility archive exceeds 4MB budget: ${file.length()}"
        }

        val entries = linkedMapOf<String, ByteArray>()
        ZipFile(file).use { zip ->
            val seenNames = mutableSetOf<String>()
            var totalBytes = 0L
            for (ze in zip.entries()) {
                val name = ze.name
                check(!name.startsWith("/") && !name.contains('\\') && name.split('/').none { it.isEmpty() || it == ".." }) {
                    "Unsafe ZIP entry path in .bilp: $name"
                }
                check(seenNames.add(name)) { "Duplicate ZIP entry in .bilp: $name" }
                check(seenNames.size <= MAX_ZIP_ENTRIES) { "Too many ZIP entries in .bilp: ${seenNames.size}" }
                val bytes = zip.getInputStream(ze).use { input -> input.readNBytes(MAX_SINGLE_ENTRY_BYTES + 1) }
                check(bytes.size <= MAX_SINGLE_ENTRY_BYTES) { "ZIP entry exceeds size budget: $name (${bytes.size})" }
                totalBytes += bytes.size
                check(totalBytes <= MAX_TOTAL_UNCOMPRESSED_BYTES) { ".bilp total uncompressed size exceeds budget: $totalBytes" }
                entries[name] = bytes
            }

            check(entries.keys == EXPECTED_BILP_ENTRIES) {
                "Pure-DEX comment-visibility .bilp must contain exactly $EXPECTED_BILP_ENTRIES, got ${entries.keys.sorted()}"
            }
            check("manifest.json" in entries) { "Missing manifest.json" }
            check("payload-index.json" in entries) { "Missing payload-index.json" }
            check("settings_schema.json" in entries) { "Missing settings_schema.json" }
            check("META-INF/BILP_SIG.json" in entries) { "Missing META-INF/BILP_SIG.json" }
            check("META-INF/BILP_SIGNER.json" !in entries) { "Official comment-visibility package must not embed BILP_SIGNER.json" }
            check(entries.keys.none { it.lowercase(Locale.ROOT).endsWith(".so") }) {
                "Pure-DEX comment-visibility .bilp must not bundle native .so libraries"
            }
            check(entries.keys.none {
                val lower = it.lowercase(Locale.ROOT)
                lower.endsWith(".apk") || lower.endsWith(".jar") || lower.endsWith(".aar")
            }) { "Pure-DEX comment-visibility .bilp must not bundle nested APK/JAR/AAR archives" }

            for ((name, bytes) in entries) {
                if (name.endsWith(".dex")) {
                    BilDexClassDefCheck.verifyNoDefinedPackagePrefix(
                        bytes,
                        name,
                        "Lcom/bilab/plugin/api/"
                    )
                }
            }
            check(PAYLOAD_DEX_PATH in entries) { "Missing required payload entry: $PAYLOAD_DEX_PATH" }
            for (name in listOf("manifest.json", "payload-index.json", "settings_schema.json", "META-INF/BILP_SIG.json")) {
                check(entries.getValue(name).size <= MAX_JSON_ENTRY_BYTES) { "Metadata entry exceeds JSON budget: $name" }
            }
        }

        val rootDex = entries.getValue("classes.dex")
        val payloadDex = entries.getValue(PAYLOAD_DEX_PATH)
        check(rootDex.size <= MAX_ROOT_DEX_BYTES) { "Root classes.dex exceeds tiny entry budget: ${rootDex.size}" }
        check(payloadDex.isNotEmpty() && payloadDex.size <= MAX_DEX_ENTRY_BYTES) {
            "Payload DEX size out of budget: ${payloadDex.size}"
        }
        BilBilpPureDexSupport.verifyCommentVisibilityDexLayout(rootDex, payloadDex)

        val manifest = parseJsonObject(entries.getValue("manifest.json"), "manifest.json")
        check(manifest["id"] == PLUGIN_ID) { "manifest.json id mismatch: ${manifest["id"]}" }
        check((manifest["versionCode"] as? Number)?.toInt() == expectedVersionCode.get()) {
            "manifest.json versionCode mismatch: ${manifest["versionCode"]}"
        }
        check(manifest["versionName"] == expectedVersionName.get()) {
            "manifest.json versionName mismatch: ${manifest["versionName"]}"
        }
        check(manifest["displayName"] == "评论可见性核验") { "manifest.json displayName must be 评论可见性核验" }
        check(manifest["tier"] == "SIGNED_CODE") { "manifest.json tier must be SIGNED_CODE" }
        check((manifest["minApiLevel"] as? Number)?.toInt() == 2) { "manifest.json minApiLevel must be 2" }
        check((manifest["maxApiLevel"] as? Number)?.toInt() == 2) { "manifest.json maxApiLevel must be 2" }
        check((manifest["minHostVersionCode"] as? Number)?.toLong() == 1L) { "manifest.json minHostVersionCode must be 1" }
        check(manifest["permissions"] == listOf("L1_CONTENT_FILTER")) {
            "manifest.json permissions must be exactly [L1_CONTENT_FILTER]: ${manifest["permissions"]}"
        }
        check(manifest["entryClass"] == ENTRY_CLASS) { "manifest.json entryClass must be $ENTRY_CLASS" }
        check(manifest["targetProcesses"] == listOf("MAIN")) {
            "manifest.json targetProcesses must be exactly [MAIN]: ${manifest["targetProcesses"]}"
        }
        val pubKeySha = manifest["publicKeySha256"] as? String
        check(pubKeySha != null && SHA256_HEX_REGEX.matches(pubKeySha)) {
            "manifest.json publicKeySha256 must be 64 lowercase hex chars"
        }
        val requires = manifest["requires"] as? List<*>
        check(requires != null && requires.size == 1) { "manifest.json requires must contain only $CAPABILITY_EVIDENCE" }
        val req = requires.firstOrNull() as? Map<*, *>
        check(req != null) { "manifest.json requires[0] must be an object" }
        check(req["capabilityId"] == CAPABILITY_EVIDENCE) { "requires capabilityId must be $CAPABILITY_EVIDENCE" }
        check((req["minVersion"] as? Number)?.toInt() == 1 && (req["maxVersion"] as? Number)?.toInt() == 1) {
            "requires version range must be 1..1"
        }
        check(req["accessMode"] == "OBSERVE" && req["optional"] != true) {
            "requires must be non-optional OBSERVE accessMode"
        }

        val payloadIndex = parseJsonObject(entries.getValue("payload-index.json"), "payload-index.json")
        check((payloadIndex["formatVersion"] as? Number)?.toInt() == 2) { "payload-index formatVersion must be 2" }
        val pEntries = payloadIndex["entries"] as? List<*>
        check(pEntries != null && pEntries.size == 1) { "payload-index entries must contain only the evidence DEX" }
        val pe = pEntries.firstOrNull() as? Map<*, *>
        check(pe != null) { "payload-index entry must be an object" }
        check(pe["path"] == PAYLOAD_DEX_PATH) { "payload-index path must be $PAYLOAD_DEX_PATH, got ${pe["path"]}" }
        check(pe["capabilityId"] == CAPABILITY_EVIDENCE) { "payload-index capabilityId must be $CAPABILITY_EVIDENCE" }
        check(pe["kind"] == "DEX" && pe["abi"] == null) { "payload-index entry must be unbound DEX kind without ABI" }
        check((pe["size"] as? Number)?.toLong() == payloadDex.size.toLong()) {
            "payload-index size ${pe["size"]} != actual payload DEX size ${payloadDex.size}"
        }
        check(pe["sha256"] == BilBilpPureDexSupport.sha256Hex(payloadDex)) {
            "payload-index sha256 does not match actual payload DEX bytes"
        }

        val schema = parseJsonObject(entries.getValue("settings_schema.json"), "settings_schema.json")
        check(schema["pluginId"] == PLUGIN_ID) { "settings_schema.json pluginId mismatch: ${schema["pluginId"]}" }
        check((schema["schemaVersion"] as? Number)?.toInt() == 1) { "settings_schema.json schemaVersion must be 1" }
        val fields = schema["fields"] as? List<*>
        check(fields != null && fields.size == 4) { "settings_schema.json must declare 4 structured fields" }
        val byKey = fields.mapNotNull { it as? Map<*, *> }.associateBy { it["key"] as? String }
        val field = byKey[SETTINGS_KEY]
        check(field != null) { "settings_schema.json missing freshness field $SETTINGS_KEY" }
        check(field["type"] == "enum") { "settings field type must be enum" }
        check(field["options"] == listOf("1 分钟", "5 分钟", "15 分钟")) {
            "settings field options must be [1 分钟, 5 分钟, 15 分钟]: ${field["options"]}"
        }
        check(field["defaultValue"] == "5 分钟") { "settings field defaultValue must be 5 分钟" }
        val description = field["description"] as? String
        check(
            description != null &&
                description.contains("过期后只展示证据不足") &&
                description.contains("修改后重启生效") &&
                description.contains("不提供虚假的公开可见核验承诺")
        ) { "settings description must state expiry insufficient-evidence fallback, restart to apply and honest scope" }
        val autoCheck = byKey[SETTINGS_KEY_AUTO_CHECK]
        check(autoCheck != null && autoCheck["type"] == "bool" && autoCheck["defaultValue"] == true) {
            "settings_schema.json missing valid auto_check_on_send bool field"
        }
        val recheckDelay = byKey[SETTINGS_KEY_RECHECK_DELAY]
        check(
            recheckDelay != null &&
                recheckDelay["type"] == "enum" &&
                recheckDelay["options"] == listOf("关闭", "30 秒", "60 秒", "180 秒") &&
                recheckDelay["defaultValue"] == "60 秒"
        ) { "settings_schema.json missing valid recheck_delay enum field" }
        val anonFp = byKey[SETTINGS_KEY_ANON_FP]
        check(anonFp != null && anonFp["type"] == "bool" && anonFp["defaultValue"] == true) {
            "settings_schema.json missing valid anonymous_fingerprint bool field"
        }

        val sig = parseJsonObject(entries.getValue("META-INF/BILP_SIG.json"), "META-INF/BILP_SIG.json")
        check((sig["schemaVersion"] as? Number)?.toInt() == 1) { "BILP_SIG.json schemaVersion must be 1" }
        check((sig["keyId"] as? String)?.isNotBlank() == true) { "BILP_SIG.json keyId must be non-blank" }
        val sigAlg = sig["algorithm"] as? String
        check(sigAlg == "SHA256withECDSA" || sigAlg == "Ed25519") { "BILP_SIG.json unsupported algorithm: $sigAlg" }
        val expectedSignableDigest = BilBilpPureDexSupport.computeSignableDigest(entries)
        check(sig["payloadSha256"] == expectedSignableDigest) {
            "BILP_SIG.json payloadSha256 does not match canonical package digest"
        }
        check((sig["publicKeySha256"] as? String)?.lowercase(Locale.ROOT) == pubKeySha.lowercase(Locale.ROOT)) {
            "BILP_SIG.json publicKeySha256 does not match manifest.json publicKeySha256"
        }
        val sigB64 = sig["signature"] as? String
        check(!sigB64.isNullOrBlank()) { "BILP_SIG.json signature must be non-blank" }
        val decodedSig = runCatching { Base64.getDecoder().decode(sigB64) }.getOrNull()
        check(decodedSig != null && decodedSig.isNotEmpty()) { "BILP_SIG.json signature is not valid non-empty Base64" }

        logger.lifecycle("Validated pure-DEX .bilp v2 comment-visibility: ${file.name} (${file.length()} bytes)")
    }

    private fun parseJsonObject(bytes: ByteArray, label: String): Map<*, *> {
        val parsed = groovy.json.JsonSlurper().parseText(bytes.toString(Charsets.UTF_8))
        return parsed as? Map<*, *> ?: throw IllegalStateException("$label must be a JSON object")
    }

    companion object {
        private const val PLUGIN_ID = "com.bilab.plugin.comment.visibility"
        private const val ENTRY_CLASS = "com.bilab.plugin.comment.visibility.CommentVisibilityPluginEntry"
        private const val CAPABILITY_EVIDENCE = "host.comment.visibility_evidence"
        private const val PAYLOAD_DEX_PATH = "payloads/host.comment.visibility_evidence/comment_visibility.dex"
        private const val SETTINGS_KEY = "plg.com.bilab.plugin.comment.visibility.freshness"
        private const val SETTINGS_KEY_AUTO_CHECK = "plg.com.bilab.plugin.comment.visibility.auto_check_on_send"
        private const val SETTINGS_KEY_RECHECK_DELAY = "plg.com.bilab.plugin.comment.visibility.recheck_delay"
        private const val SETTINGS_KEY_ANON_FP = "plg.com.bilab.plugin.comment.visibility.anonymous_fingerprint"
        private val SHA256_HEX_REGEX = Regex("[0-9a-f]{64}")
        private const val MAX_PACKAGE_BYTES = 4L * 1024L * 1024L
        private const val MAX_ROOT_DEX_BYTES = 256 * 1024
        private const val MAX_DEX_ENTRY_BYTES = 16 * 1024 * 1024
        private const val MAX_JSON_ENTRY_BYTES = 256 * 1024
        private const val MAX_SINGLE_ENTRY_BYTES = MAX_DEX_ENTRY_BYTES
        private const val MAX_TOTAL_UNCOMPRESSED_BYTES = 32L * 1024L * 1024L
        private const val MAX_ZIP_ENTRIES = 16
        private val EXPECTED_BILP_ENTRIES = setOf(
            "classes.dex",
            PAYLOAD_DEX_PATH,
            "manifest.json",
            "payload-index.json",
            "settings_schema.json",
            "META-INF/BILP_SIG.json"
        )
    }
}

val bilpVersionCode = providers.gradleProperty("bilp.versionCode").map { it.toInt() }.orElse(1)
val bilpVersionName = providers.gradleProperty("bilp.versionName").orElse("1.0.0")

val packageBilp = tasks.register<PackageCommentVisibilityBilpTask>("packageBilp") {
    group = "build"
    description = "Builds the signed pure-DEX .bilp v2 package for the comment visibility plugin"
    sdkDirectoryPath.set(androidComponents.sdkComponents.sdkDirectory.map { it.asFile.absolutePath })
    compileSdkLevel.set(providers.gradleProperty("project.android.compileSdk").map { it.toInt() })
    pluginVersionCode.set(bilpVersionCode)
    pluginVersionName.set(bilpVersionName)
    d8Libraries.from(configurations.named("releaseCompileClasspath"))
    compiledClassesDirs.from(
        tasks.named("compileReleaseKotlin").map { (it as org.jetbrains.kotlin.gradle.tasks.KotlinCompile).destinationDirectory }
    )
    providers.gradleProperty("bilp.signKeyPath").orNull?.let { signKeyFile.set(file(it)) }
    providers.environmentVariable("BILP_SIGN_KEY_PEM").orNull?.let { signKeyPem.set(it) }
    signKeyId.set(
        providers.gradleProperty("bilp.signKeyId")
            .orElse(providers.environmentVariable("BILP_SIGN_KEY_ID"))
            .orElse("bilab-root-ecdsa-p256-v1")
    )
    signAlgorithm.set(
        providers.gradleProperty("bilp.signAlgorithm")
            .orElse(providers.environmentVariable("BILP_SIGN_ALGORITHM"))
            .orElse("SHA256withECDSA")
    )
    providers.gradleProperty("bilp.signPublicKeySha256")
        .orElse(providers.environmentVariable("BILP_SIGN_PUBLIC_KEY_SHA256"))
        .orNull?.let { signPublicKeySha256.set(it) }
    ephemeralTestKey.set(providers.gradleProperty("bilp.ephemeralTestKey").map { it.toBooleanStrict() }.orElse(false))
    outputBilp.set(
        layout.buildDirectory.file(pluginVersionName.map { "outputs/bilp/bilab-comment-visibility-v$it.bilp" })
    )
}

tasks.register<ValidateCommentVisibilityBilpTask>("validateBilp") {
    group = "verification"
    description = "Validates DEX class_defs split, signature envelope, payload digest/path, settings and budgets"
    bilpFile.set(packageBilp.flatMap { it.outputBilp })
    expectedVersionCode.set(bilpVersionCode)
    expectedVersionName.set(bilpVersionName)
}
