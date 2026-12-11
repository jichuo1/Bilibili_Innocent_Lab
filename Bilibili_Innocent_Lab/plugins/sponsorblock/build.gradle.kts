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
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.EllipticCurve
import java.security.spec.PKCS8EncodedKeySpec
import java.time.LocalDateTime
import java.util.Base64
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    alias(libs.plugins.android.library)
    id("com.bilibili.innocentlab.elf16kb")
}

android {
    namespace = "com.bilab.plugin.sponsorblock"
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
    testImplementation(libs.test.org.json)
}

abstract class PackageSponsorBlockBilpTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val compiledClassesDirs: ConfigurableFileCollection

    @get:Classpath
    abstract val d8Libraries: ConfigurableFileCollection

    @get:Input
    abstract val sdkDirectoryPath: Property<String>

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
        val d8Tool = locateD8(sdkDir)
        val androidJar = locateAndroidJar(sdkDir, 37)

        val workDir = temporaryDir.apply {
            deleteRecursively()
            mkdirs()
        }
        val entryClassesDir = File(workDir, "entry-classes").apply { mkdirs() }
        val runtimeCapDir = File(workDir, "runtime-cap-classes").apply { mkdirs() }
        val entryOutDir = File(workDir, "entry-dex").apply { mkdirs() }
        val runtimeOutDir = File(workDir, "runtime-dex").apply { mkdirs() }

        for (dir in compiledClassesDirs.files) {
            if (!dir.isDirectory) continue
            dir.walkTopDown().filter { it.isFile && it.extension == "class" }.forEach { cls ->
                val rel = cls.relativeTo(dir).invariantSeparatorsPath
                if (rel.startsWith("com/bilab/plugin/api/")) return@forEach
                val targetRoot = if (rel == "com/bilab/plugin/sponsorblock/SponsorBlockPluginEntry.class" ||
                    rel.startsWith("com/bilab/plugin/sponsorblock/SponsorBlockPluginEntry$")
                ) {
                    entryClassesDir
                } else {
                    runtimeCapDir
                }
                val dst = File(targetRoot, rel)
                dst.parentFile.mkdirs()
                cls.copyTo(dst, overwrite = true)
            }
        }

        val entryInputs = entryClassesDir.walkTopDown().filter { it.isFile && it.extension == "class" }.toList()
        check(entryInputs.isNotEmpty()) { "Missing SponsorBlockPluginEntry.class" }
        val runtimeInputs = runtimeCapDir.walkTopDown().filter { it.isFile && it.extension == "class" }.toList()
        check(runtimeInputs.isNotEmpty()) { "Missing SponsorBlockPluginFactory / client classes" }

        val classpathLibs = listOf(androidJar) + d8Libraries.files.filter { it.exists() }
        runD8(d8Tool, classpathLibs, entryInputs, entryOutDir)
        runD8(d8Tool, classpathLibs, runtimeInputs, runtimeOutDir)

        val rootDex = File(entryOutDir, "classes.dex")
            .also { check(it.isFile) { "d8 produced no root classes.dex" } }
            .readBytes()
        val runtimeDex = File(runtimeOutDir, "classes.dex")
            .also { check(it.isFile) { "d8 produced no capability runtime dex" } }
            .readBytes()

        val entries = linkedMapOf<String, ByteArray>()
        val payloadEntriesJson = mutableListOf<String>()

        fun addPayload(path: String, capId: String, kind: String, data: ByteArray) {
            entries[path] = data
            val sha = sha256Hex(data)
            payloadEntriesJson += """{"path":"$path","capabilityId":"$capId","kind":"$kind","size":${data.size},"sha256":"$sha"}"""
        }

        entries["classes.dex"] = rootDex
        addPayload("payloads/$CAP_CLIENT/sponsorblock_client.dex", CAP_CLIENT, "DEX", runtimeDex)

        val payloadIndexJson = """{"formatVersion":2,"entries":[${payloadEntriesJson.joinToString(",")}]}"""
            .toByteArray(Charsets.UTF_8)
        entries["payload-index.json"] = payloadIndexJson
        entries["settings_schema.json"] = SETTINGS_SCHEMA_JSON.toByteArray(Charsets.UTF_8)

        val (keyId, algorithm, privateKey, pubSha256) = resolveSigningKey()
        val vCode = pluginVersionCode.get()
        val vName = pluginVersionName.get()
        val manifestJson = """{"id":"$PLUGIN_ID","versionCode":$vCode,"versionName":"$vName","displayName":"商单片段跳过（SponsorBlock）","tier":"SIGNED_CODE","minApiLevel":2,"maxApiLevel":2,"minHostVersionCode":1,"permissions":["L1_CONTENT_FILTER"],"entryClass":"com.bilab.plugin.sponsorblock.SponsorBlockPluginEntry","publicKeySha256":"$pubSha256","targetProcesses":["MAIN"],"requires":[{"capabilityId":"$CAP_CLIENT","minVersion":1,"maxVersion":1}]}"""
            .toByteArray(Charsets.UTF_8)
        entries["manifest.json"] = manifestJson

        val signableDigest = computeSignableDigest(entries)
        val sigEnvelope = signEnvelope(keyId, algorithm, signableDigest, privateKey, pubSha256)
        entries["META-INF/BILP_SIG.json"] = sigEnvelope.toByteArray(Charsets.UTF_8)

        val target = outputBilp.get().asFile
        target.parentFile.mkdirs()
        val fixedTime = LocalDateTime.of(2026, 1, 1, 0, 0)
        ZipOutputStream(target.outputStream().buffered()).use { zos ->
            for (name in entries.keys.sorted()) {
                val data = entries.getValue(name)
                val ze = ZipEntry(name).apply { setTimeLocal(fixedTime) }
                zos.putNextEntry(ze)
                zos.write(data)
                zos.closeEntry()
            }
        }
        logger.lifecycle("Built signed .bilp v2 sponsorblock: ${target.absolutePath} (${target.length()} bytes)")
    }

    private data class SigningMaterial(
        val keyId: String,
        val algorithm: String,
        val privateKey: PrivateKey,
        val publicKeySha256: String
    )

    private fun resolveSigningKey(): SigningMaterial {
        val rawPem = signKeyFile.orNull?.asFile?.takeIf { it.isFile }?.readText(Charsets.UTF_8)
            ?: signKeyPem.orNull?.takeIf { it.isNotBlank() }
        if (rawPem != null) {
            val cleaned = rawPem
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replace(Regex("\\s+"), "")
            val pkcs8 = Base64.getDecoder().decode(cleaned)
            val spec = PKCS8EncodedKeySpec(pkcs8)
            val explicitPubSha = signPublicKeySha256.orNull?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
            if (explicitPubSha != null) {
                require(Regex("[0-9a-f]{64}").matches(explicitPubSha)) {
                    "Invalid signPublicKeySha256 format"
                }
            }
            val requestedAlg = signAlgorithm.get().trim()
            if (requestedAlg.equals("Ed25519", ignoreCase = true)) {
                val edPriv = KeyFactory.getInstance("Ed25519").generatePrivate(spec)
                val pubSha = explicitPubSha ?: extractPublicKeySha(edPriv)
                return SigningMaterial(signKeyId.get(), "Ed25519", edPriv, pubSha)
            }
            val ecPair = runCatching {
                val kf = KeyFactory.getInstance("EC")
                val priv = kf.generatePrivate(spec)
                val pub = explicitPubSha ?: extractPublicKeySha(priv)
                SigningMaterial(signKeyId.get(), "SHA256withECDSA", priv, pub)
            }.getOrNull()
            if (ecPair != null) return ecPair
            val edPriv = KeyFactory.getInstance("Ed25519").generatePrivate(spec)
            val pubSha = explicitPubSha ?: extractPublicKeySha(edPriv)
            return SigningMaterial(signKeyId.get(), "Ed25519", edPriv, pubSha)
        }
        check(ephemeralTestKey.get()) {
            "Missing BILP signing key. Provide BILP_SIGN_KEY_PEM / -Pbilp.signKeyPath or -Pbilp.ephemeralTestKey=true"
        }
        val kpg = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val kp = kpg.generateKeyPair()
        val pubSha = sha256Hex(kp.public.encoded)
        return SigningMaterial("ephemeral-test-ecdsa", "SHA256withECDSA", kp.private, pubSha)
    }

    private fun extractPublicKeySha(privateKey: PrivateKey): String {
        if (privateKey is ECPrivateKey) {
            val curveSpec = privateKey.params
            val pubBytes = deriveEcPublicKeyEncoded(privateKey.s, curveSpec)
            if (pubBytes != null) return sha256Hex(pubBytes)
        }
        error("Unable to derive publicKeySha256 automatically; pass -Pbilp.signPublicKeySha256 or use EC PKCS8 key")
    }

    private fun deriveEcPublicKeyEncoded(s: BigInteger, params: ECParameterSpec): ByteArray? {
        val g = params.generator
        val q = multiplyEcPoint(g, s, params.curve)
        val kf = KeyFactory.getInstance("EC")
        return kf.generatePublic(ECPublicKeySpec(q, params)).encoded
    }

    private fun multiplyEcPoint(point: ECPoint, k: BigInteger, curve: EllipticCurve): ECPoint {
        val field = curve.field as ECFieldFp
        val p = field.p
        val a = curve.a
        fun add(p1: ECPoint, p2: ECPoint): ECPoint {
            if (p1 == ECPoint.POINT_INFINITY) return p2
            if (p2 == ECPoint.POINT_INFINITY) return p1
            val three = BigInteger.valueOf(3)
            val two = BigInteger.valueOf(2)
            val lambda = if (p1.affineX == p2.affineX) {
                if (p1.affineY != p2.affineY || p1.affineY == BigInteger.ZERO) return ECPoint.POINT_INFINITY
                val num = three.multiply(p1.affineX.pow(2)).add(a).mod(p)
                val den = two.multiply(p1.affineY).modInverse(p)
                num.multiply(den).mod(p)
            } else {
                val num = p2.affineY.subtract(p1.affineY).mod(p)
                val den = p2.affineX.subtract(p1.affineX).modInverse(p)
                num.multiply(den).mod(p)
            }
            val x3 = lambda.pow(2).subtract(p1.affineX).subtract(p2.affineX).mod(p)
            val y3 = lambda.multiply(p1.affineX.subtract(x3)).subtract(p1.affineY).mod(p)
            return ECPoint(x3, y3)
        }
        var res = ECPoint.POINT_INFINITY
        var cur = point
        var scalar = k
        while (scalar.signum() > 0) {
            if (scalar.testBit(0)) res = add(res, cur)
            cur = add(cur, cur)
            scalar = scalar.shiftRight(1)
        }
        return res
    }

    companion object {
        private const val PLUGIN_ID = "com.bilab.plugin.sponsorblock"
        private const val CAP_CLIENT = "host.player.sponsorblock_client"
        private const val SETTINGS_SCHEMA_JSON =
            """{"pluginId":"com.bilab.plugin.sponsorblock","schemaVersion":1,"fields":[{"type":"enum","key":"plg.com.bilab.plugin.sponsorblock.server_preset","title":"商单服务器预设","description":"选择用于查询社区商单标注的服务器节点；选择「自定义」时使用下方填写的 HTTPS 地址。仅向所选单一服务器发送视频编号 SHA-256 前 4 位，修改后重启哔哩哔哩生效。","options":["主服务器 (bsb.prts.cc)","镜像 1 (bsb.nkbe.top)","镜像 2 (bsb.mugendaimewtype.com)","自定义"],"defaultValue":"主服务器 (bsb.prts.cc)","exportPolicy":"EXPORTABLE"},{"type":"text","key":"plg.com.bilab.plugin.sponsorblock.custom_server_url","title":"自定义服务器地址","description":"仅在上方选择「自定义」时生效，须填写完整 https:// 根地址（例如 https://bsb.prts.cc），不支持 http://、查询参数或凭据。","defaultValue":"","maxLength":256,"exportPolicy":"EXPORTABLE"}]}"""

        private fun locateD8(sdkDir: File): File {
            val bt = File(sdkDir, "build-tools").listFiles()?.filter { it.isDirectory }
                ?.sortedByDescending { it.name } ?: emptyList()
            for (dir in bt) {
                val jar = File(dir, "lib/d8.jar")
                if (jar.isFile) return jar
            }
            error("Unable to locate d8.jar under ${sdkDir.absolutePath}/build-tools")
        }

        private fun locateAndroidJar(sdkDir: File, compileSdk: Int): File {
            val preferred = File(sdkDir, "platforms/android-$compileSdk/android.jar")
            if (preferred.isFile) return preferred
            return File(sdkDir, "platforms").listFiles()?.filter { it.isDirectory }
                ?.mapNotNull { File(it, "android.jar").takeIf(File::isFile) }
                ?.sortedByDescending { it.parentFile.name }?.firstOrNull()
                ?: error("Unable to locate android.jar under ${sdkDir.absolutePath}/platforms")
        }

        private fun runD8(d8Jar: File, classpathJars: List<File>, inputs: List<File>, outDir: File) {
            val javaExe = File(System.getProperty("java.home"), if (File.separatorChar == '\\') "bin/java.exe" else "bin/java")
            val cmd = mutableListOf(
                javaExe.absolutePath, "-cp", d8Jar.absolutePath, "com.android.tools.r8.D8",
                "--min-api", "27",
                "--output", outDir.absolutePath
            )
            for (lib in classpathJars) {
                cmd += "--lib"
                cmd += lib.absolutePath
            }
            for (inp in inputs) {
                cmd += inp.absolutePath
            }
            val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().readText()
            val code = proc.waitFor()
            check(code == 0) { "d8 failed ($code):\n$out" }
        }

        private fun computeSignableDigest(entries: Map<String, ByteArray>): String {
            val sorted = entries.entries.sortedBy { it.key }
            val baos = ByteArrayOutputStream()
            DataOutputStream(baos).use { out ->
                out.writeInt(sorted.size)
                for ((name, bytes) in sorted) {
                    val nameBytes = name.toByteArray(Charsets.UTF_8)
                    out.writeInt(nameBytes.size)
                    out.write(nameBytes)
                    out.writeLong(bytes.size.toLong())
                    val shaBytes = sha256Hex(bytes).toByteArray(Charsets.US_ASCII)
                    out.writeInt(shaBytes.size)
                    out.write(shaBytes)
                }
            }
            return sha256Hex(baos.toByteArray())
        }

        private fun signEnvelope(
            keyId: String,
            algorithm: String,
            signableDigest: String,
            privateKey: PrivateKey,
            pubSha256: String
        ): String {
            val sig = Signature.getInstance(algorithm).apply {
                initSign(privateKey)
                update("bilp.sig.v1:$signableDigest".toByteArray(Charsets.UTF_8))
            }.sign()
            val sigB64 = Base64.getEncoder().encodeToString(sig)
            return """{"schemaVersion":1,"keyId":"$keyId","algorithm":"$algorithm","payloadSha256":"$signableDigest","signature":"$sigB64","publicKeySha256":"$pubSha256"}"""
        }

        private fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(Locale.ROOT, it) }
    }
}

abstract class ValidateSponsorBlockBilpTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val bilpFile: RegularFileProperty

    @TaskAction
    fun validate() {
        val file = bilpFile.get().asFile
        check(file.isFile && file.length() > 0L) { "Missing .bilp output: ${file.absolutePath}" }
        check(file.length() <= 4L * 1024L * 1024L) { "Pure-DEX sponsorblock archive exceeds 4MB budget: ${file.length()}" }
        ZipFile(file).use { zip ->
            val entries = zip.entries().asSequence().map { it.name to zip.getInputStream(it).use { s -> s.readAllBytes() } }.toMap()
            check("manifest.json" in entries) { "Missing manifest.json" }
            check("payload-index.json" in entries) { "Missing payload-index.json" }
            check("settings_schema.json" in entries) { "Missing settings_schema.json" }
            check("META-INF/BILP_SIG.json" in entries) { "Missing META-INF/BILP_SIG.json" }
            check("META-INF/BILP_SIGNER.json" !in entries) { "Official sponsorblock package must not embed BILP_SIGNER.json" }
            check(entries.keys.none { it.endsWith(".so") }) { "Pure-DEX sponsorblock .bilp must not bundle native .so libraries" }
            val rootDex = entries["classes.dex"]?.toString(Charsets.ISO_8859_1) ?: error("Missing classes.dex")
            check(!rootDex.contains("Lcom/bilab/plugin/api/spi/PluginSponsorBlockFactory;")) { "Root classes.dex must stay tiny" }
            check(!rootDex.contains("Ljava/net/HttpURLConnection;")) { "Root classes.dex must not reference HTTP client classes" }
            val manifest = entries.getValue("manifest.json").toString(Charsets.UTF_8)
            check(manifest.contains("\"minApiLevel\":2") && manifest.contains("\"capabilityId\":\"host.player.sponsorblock_client\"")) {
                "SponsorBlock package must declare API level 2 and host.player.sponsorblock_client capability"
            }
            val schema = entries.getValue("settings_schema.json").toString(Charsets.UTF_8)
            for (token in listOf(
                "plg.com.bilab.plugin.sponsorblock.server_preset",
                "plg.com.bilab.plugin.sponsorblock.custom_server_url",
                "bsb.prts.cc",
                "bsb.nkbe.top",
                "bsb.mugendaimewtype.com"
            )) {
                check(schema.contains(token)) { "settings_schema.json missing required token: $token" }
            }
            for ((name, bytes) in entries) {
                if (name.endsWith(".dex")) {
                    BilDexClassDefCheck.verifyNoDefinedPackagePrefix(
                        bytes,
                        name,
                        "Lcom/bilab/plugin/api/"
                    )
                }
            }
            check("payloads/host.player.sponsorblock_client/sponsorblock_client.dex" in entries) {
                "Missing required payload entry: payloads/host.player.sponsorblock_client/sponsorblock_client.dex"
            }
        }
        logger.lifecycle("Validated .bilp v2 sponsorblock: ${file.name} (${file.length()} bytes)")
    }
}

val packageBilp = tasks.register<PackageSponsorBlockBilpTask>("packageBilp") {
    sdkDirectoryPath.set(androidComponents.sdkComponents.sdkDirectory.map { it.asFile.absolutePath })
    pluginVersionCode.set(providers.gradleProperty("bilp.versionCode").map { it.toInt() }.orElse(1))
    pluginVersionName.set(providers.gradleProperty("bilp.versionName").orElse("1.0.0"))
    val releaseCompile = configurations.named("releaseCompileClasspath")
    d8Libraries.from(releaseCompile)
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
    val outFile = layout.buildDirectory.file(
        pluginVersionName.map { "outputs/bilp/bilab-sponsorblock-v$it.bilp" }
    )
    outputBilp.set(outFile)
}

tasks.register<ValidateSponsorBlockBilpTask>("validateBilp") {
    bilpFile.set(packageBilp.flatMap { it.outputBilp })
}
