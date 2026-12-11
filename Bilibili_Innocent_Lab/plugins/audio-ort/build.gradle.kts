import com.bilibili.innocentlab.buildlogic.BilDexClassDefCheck
import com.bilibili.innocentlab.buildlogic.BilMediaElf16KbCheck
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
import java.net.HttpURLConnection
import java.net.URI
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
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

plugins {
    alias(libs.plugins.android.library)
    id("com.bilibili.innocentlab.elf16kb")
}

android {
    namespace = "com.bilab.plugin.audio.ort"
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
    implementation(libs.onnxruntime.android)
}

abstract class PackageAudioOrtBilpTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val compiledClassesDirs: ConfigurableFileCollection

    @get:Classpath
    abstract val ortAarFiles: ConfigurableFileCollection

    @get:Classpath
    abstract val d8Libraries: ConfigurableFileCollection

    @get:Input
    abstract val sdkDirectoryPath: Property<String>

    @get:Input
    abstract val pluginVersionCode: Property<Int>

    @get:Input
    abstract val pluginVersionName: Property<String>

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val modelFile: RegularFileProperty

    @get:Input
    abstract val allowModelDownload: Property<Boolean>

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
        val aar = ortAarFiles.files.singleOrNull { it.extension.equals("aar", ignoreCase = true) }
            ?: error("Expected single onnxruntime-android AAR, got: ${ortAarFiles.files}")
        check(sha256Hex(aar.readBytes()) == PINNED_ORT_AAR_SHA256) {
            "onnxruntime-android AAR digest mismatch against pinned 1.32.0"
        }

        val workDir = temporaryDir.apply {
            deleteRecursively()
            mkdirs()
        }
        val entryClassesDir = File(workDir, "entry-classes").apply { mkdirs() }
        val ortCapDir = File(workDir, "ort-cap-classes").apply { mkdirs() }
        val entryOutDir = File(workDir, "entry-dex").apply { mkdirs() }
        val ortOutDir = File(workDir, "ort-dex").apply { mkdirs() }

        for (dir in compiledClassesDirs.files) {
            if (!dir.isDirectory) continue
            dir.walkTopDown().filter { it.isFile && it.extension == "class" }.forEach { cls ->
                val rel = cls.relativeTo(dir).invariantSeparatorsPath
                if (rel.startsWith("com/bilab/plugin/api/")) return@forEach
                val targetRoot = if (rel == "com/bilab/plugin/audio/ort/AudioOrtPluginEntry.class" ||
                    rel.startsWith("com/bilab/plugin/audio/ort/AudioOrtPluginEntry$")
                ) {
                    entryClassesDir
                } else {
                    ortCapDir
                }
                val dst = File(targetRoot, rel)
                dst.parentFile.mkdirs()
                cls.copyTo(dst, overwrite = true)
            }
        }

        val ortClassesJar = File(workDir, "ort-classes.jar")
        val libEntries = mutableListOf<Triple<String, String, ByteArray>>()
        ZipFile(aar).use { zip ->
            val classesEntry = requireNotNull(zip.getEntry("classes.jar")) { "Missing classes.jar in ORT AAR" }
            ZipOutputStream(ortClassesJar.outputStream().buffered()).use { zos ->
                ZipInputStream(zip.getInputStream(classesEntry).buffered()).use { inner ->
                    while (true) {
                        val e = inner.nextEntry ?: break
                        if (!e.isDirectory && e.name.endsWith(".class") &&
                            !e.name.startsWith("com/bilab/plugin/api/")
                        ) {
                            zos.putNextEntry(ZipEntry(e.name))
                            inner.copyTo(zos)
                            zos.closeEntry()
                        }
                        inner.closeEntry()
                    }
                }
            }
            for ((abi, specs) in PINNED_ORT_SOS) {
                for ((soName, expectedSpec) in specs) {
                    val entry = requireNotNull(zip.getEntry("jni/$abi/$soName")) {
                        "Missing jni/$abi/$soName in ORT AAR"
                    }
                    val bytes = zip.getInputStream(entry).use { it.readAllBytes() }
                    check(bytes.size.toLong() == expectedSpec.first) {
                        "$abi/$soName size ${bytes.size} != ${expectedSpec.first}"
                    }
                    check(sha256Hex(bytes) == expectedSpec.second) {
                        "$abi/$soName SHA-256 mismatch"
                    }
                    if (abi == "arm64-v8a") {
                        BilMediaElf16KbCheck.verifyElf64PageAlignment(bytes, "audio-ort:$abi/$soName")
                    } else {
                        BilMediaElf16KbCheck.verifyElf32PageAlignment(bytes, "audio-ort:$abi/$soName")
                    }
                    libEntries += Triple(abi, soName, bytes)
                }
            }
        }

        val entryInputs = entryClassesDir.walkTopDown().filter { it.isFile && it.extension == "class" }.toList()
        check(entryInputs.isNotEmpty()) { "Missing AudioOrtPluginEntry.class" }
        val ortCapInputs = ortCapDir.walkTopDown().filter { it.isFile && it.extension == "class" }.toList() + ortClassesJar
        check(ortCapInputs.size > 1) { "Missing AudioOrtPluginFactory / GtcrnSpeechModel classes" }

        val classpathLibs = listOf(androidJar) + d8Libraries.files.filter { it.exists() && it != aar }
        runD8(d8Tool, classpathLibs, entryInputs, entryOutDir)
        runD8(d8Tool, classpathLibs, ortCapInputs, ortOutDir)

        val rootDex = File(entryOutDir, "classes.dex").also { check(it.isFile) { "d8 produced no root classes.dex" } }.readBytes()
        val ortDex = File(ortOutDir, "classes.dex").also { check(it.isFile) { "d8 produced no capability audio_ort.dex" } }.readBytes()

        val modelBytes = resolveModelBytes(workDir)
        check(modelBytes.size.toLong() == PINNED_MODEL_SIZE) {
            "GTCRN model size ${modelBytes.size} != $PINNED_MODEL_SIZE"
        }
        check(sha256Hex(modelBytes) == PINNED_MODEL_SHA256) {
            "GTCRN model SHA-256 mismatch"
        }

        val entries = linkedMapOf<String, ByteArray>()
        val payloadEntriesJson = mutableListOf<String>()

        fun addPayload(path: String, capId: String, abi: String?, kind: String, data: ByteArray) {
            entries[path] = data
            val sha = sha256Hex(data)
            val abiField = if (abi != null) "\"abi\":\"$abi\"," else ""
            payloadEntriesJson += """{"path":"$path","capabilityId":"$capId",$abiField"kind":"$kind","size":${data.size},"sha256":"$sha"}"""
        }

        entries["classes.dex"] = rootDex
        addPayload("payloads/$CAP_AUDIO_ORT/audio_ort.dex", CAP_AUDIO_ORT, null, "DEX", ortDex)
        for ((abi, soName, soBytes) in libEntries) {
            addPayload("payloads/$CAP_AUDIO_ORT/$abi/$soName", CAP_AUDIO_ORT, abi, "NATIVE_LIB", soBytes)
        }
        addPayload("payloads/$CAP_AUDIO_ORT/common/gtcrn-dns3.onnx", CAP_AUDIO_ORT, null, "MODEL_ASSET", modelBytes)

        val payloadIndexJson = """{"formatVersion":2,"entries":[${payloadEntriesJson.joinToString(",")}]}"""
            .toByteArray(Charsets.UTF_8)
        entries["payload-index.json"] = payloadIndexJson

        val (keyId, algorithm, privateKey, pubSha256) = resolveSigningKey()
        val vCode = pluginVersionCode.get()
        val vName = pluginVersionName.get()
        val manifestJson = """{"id":"$PLUGIN_ID","versionCode":$vCode,"versionName":"$vName","displayName":"GTCRN ONNX Runtime Audio Enhancer","tier":"SIGNED_CODE","minApiLevel":1,"maxApiLevel":1,"minHostVersionCode":1,"permissions":["L2_ADAPT_AND_HOOK","L3_NATIVE_OR_PRIVILEGED"],"entryClass":"com.bilab.plugin.audio.ort.AudioOrtPluginEntry","publicKeySha256":"$pubSha256","targetProcesses":["MAIN","IJK_SERVICE"]}"""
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
        logger.lifecycle("Built signed .bilp v2 audio-ort: ${target.absolutePath} (${target.length()} bytes)")
    }

    private fun resolveModelBytes(workDir: File): ByteArray {
        val local = modelFile.orNull?.asFile
        if (local != null) {
            check(local.isFile) { "Missing -Pbilp.gtcrnModelFile: ${local.absolutePath}" }
            return local.readBytes()
        }
        check(allowModelDownload.get()) {
            "GTCRN model file missing. Pass -Pbilp.gtcrnModelFile=<path> or -Pbilp.allowModelDownload=true"
        }
        var lastError: Throwable? = null
        for (url in MODEL_URLS) {
            try {
                val conn = URI.create(url).toURL().openConnection() as HttpURLConnection
                conn.connectTimeout = 20_000
                conn.readTimeout = 30_000
                conn.instanceFollowRedirects = true
                conn.inputStream.use { input ->
                    val bytes = input.readAllBytes()
                    if (bytes.size.toLong() == PINNED_MODEL_SIZE && sha256Hex(bytes) == PINNED_MODEL_SHA256) {
                        File(workDir, "gtcrn-dns3.onnx").writeBytes(bytes)
                        return bytes
                    }
                }
            } catch (err: Throwable) {
                lastError = err
            }
        }
        throw IllegalStateException("Failed to download pinned GTCRN model", lastError)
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

    private fun multiplyEcPoint(
        point: ECPoint,
        k: BigInteger,
        curve: EllipticCurve
    ): ECPoint {
        val field = curve.field as ECFieldFp
        val p = field.p
        val a = curve.a
        fun add(p1: ECPoint, p2: ECPoint): ECPoint {
            if (p1 == ECPoint.POINT_INFINITY) return p2
            if (p2 == ECPoint.POINT_INFINITY) return p1
            val three = BigInteger.valueOf(3)
            val two = BigInteger.valueOf(2)
            val lambda = if (p1.affineX == p2.affineX) {
                if (p1.affineY != p2.affineY || p1.affineY == BigInteger.ZERO) {
                    return ECPoint.POINT_INFINITY
                }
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
        private const val PLUGIN_ID = "com.bilab.plugin.audio.ort"
        private const val CAP_AUDIO_ORT = "host.media.audio_ort"
        private const val PINNED_ORT_AAR_SHA256 = "8e8dbb412ed4939675a157702f0c1e3621b436a645af7f7244536ac20bfad628"
        private const val PINNED_MODEL_SIZE = 535190L
        private const val PINNED_MODEL_SHA256 = "b4718df6228e7bdf1a8a435cf98f838636eb2fd331acabf86ba87c5192ebcb87"
        private val MODEL_URLS = listOf(
            "https://raw.githubusercontent.com/Xiaobin-Rong/gtcrn/502ebfab64da7c4a9af78dcb9c6ceef1ebb01c73/stream/onnx_models/gtcrn_simple.onnx",
            "https://ghfast.top/https://raw.githubusercontent.com/Xiaobin-Rong/gtcrn/502ebfab64da7c4a9af78dcb9c6ceef1ebb01c73/stream/onnx_models/gtcrn_simple.onnx"
        )
        private val PINNED_ORT_SOS = mapOf(
            "arm64-v8a" to mapOf(
                "libonnxruntime.so" to (36307784L to "cdb41e8b7d0e3cb5e000c705e9904979c3b11de6e4614d2e4398e04ae8dcb1bb"),
                "libonnxruntime4j_jni.so" to (122192L to "9fcb6da1a9f6e76949a3a4e5902010d67c3db359b6b3e319b7c3b92c5db2e86e")
            ),
            "armeabi-v7a" to mapOf(
                "libonnxruntime.so" to (25791836L to "082422326f55cf41b97818a319175489cff44aadbc745d629ad30098079c8b55"),
                "libonnxruntime4j_jni.so" to (89588L to "62d0904ed2d3f8e3875542a71ead1018c3f82471ac3ae60eaf5d14162bde61f1")
            )
        )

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

abstract class ValidateAudioOrtBilpTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val bilpFile: RegularFileProperty

    @TaskAction
    fun validate() {
        val file = bilpFile.get().asFile
        check(file.isFile && file.length() > 0L) { "Missing .bilp output: ${file.absolutePath}" }
        ZipFile(file).use { zip ->
            val entries = zip.entries().asSequence().map { it.name to zip.getInputStream(it).use { s -> s.readAllBytes() } }.toMap()
            check("manifest.json" in entries) { "Missing manifest.json" }
            check("payload-index.json" in entries) { "Missing payload-index.json" }
            check("META-INF/BILP_SIG.json" in entries) { "Missing META-INF/BILP_SIG.json" }
            check("META-INF/BILP_SIGNER.json" !in entries) { "Official audio-ort package must not embed BILP_SIGNER.json" }
            val rootDex = entries["classes.dex"]?.toString(Charsets.ISO_8859_1) ?: error("Missing classes.dex")
            check(!rootDex.contains("Lai/onnxruntime/")) { "Root classes.dex must not reference ORT classes" }
            check(!rootDex.contains("Lcom/bilab/plugin/api/spi/PluginAudioSpeechFactory;")) { "Root classes.dex must stay tiny" }
            for ((name, bytes) in entries) {
                if (name.endsWith(".dex")) {
                    BilDexClassDefCheck.verifyNoDefinedPackagePrefix(
                        bytes,
                        name,
                        "Lcom/bilab/plugin/api/"
                    )
                }
                if (name.endsWith(".so")) {
                    if (name.contains("/arm64-v8a/")) BilMediaElf16KbCheck.verifyElf64PageAlignment(bytes, name)
                    else BilMediaElf16KbCheck.verifyElf32PageAlignment(bytes, name)
                }
            }
            check("payloads/host.media.audio_ort/audio_ort.dex" in entries) { "Missing capability DEX" }
            check("payloads/host.media.audio_ort/arm64-v8a/libonnxruntime.so" in entries)
            check("payloads/host.media.audio_ort/arm64-v8a/libonnxruntime4j_jni.so" in entries)
            check("payloads/host.media.audio_ort/armeabi-v7a/libonnxruntime.so" in entries)
            check("payloads/host.media.audio_ort/armeabi-v7a/libonnxruntime4j_jni.so" in entries)
            check("payloads/host.media.audio_ort/common/gtcrn-dns3.onnx" in entries)
        }
        logger.lifecycle("Validated .bilp v2 audio-ort: ${file.name}")
    }
}

val packageBilp = tasks.register<PackageAudioOrtBilpTask>("packageBilp") {
    sdkDirectoryPath.set(androidComponents.sdkComponents.sdkDirectory.map { it.asFile.absolutePath })
    pluginVersionCode.set(providers.gradleProperty("bilp.versionCode").map { it.toInt() }.orElse(1))
    pluginVersionName.set(providers.gradleProperty("bilp.versionName").orElse("1.0.0"))
    val releaseCompile = configurations.named("releaseCompileClasspath")
    val releaseRuntime = configurations.named("releaseRuntimeClasspath")
    ortAarFiles.from(
        releaseRuntime.map { cfg ->
            cfg.incoming.artifactView {
                attributes.attribute(org.gradle.api.artifacts.type.ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "aar")
                componentFilter { id ->
                    id is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
                        id.group == "com.microsoft.onnxruntime" &&
                        id.module == "onnxruntime-android"
                }
            }.files
        }
    )
    d8Libraries.from(releaseCompile)
    compiledClassesDirs.from(
        tasks.named("compileReleaseKotlin").map { (it as org.jetbrains.kotlin.gradle.tasks.KotlinCompile).destinationDirectory }
    )
    providers.gradleProperty("bilp.gtcrnModelFile").orNull?.let { modelFile.set(file(it)) }
    allowModelDownload.set(providers.gradleProperty("bilp.allowModelDownload").map { it.toBooleanStrict() }.orElse(false))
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
        pluginVersionName.map { "outputs/bilp/bilab-audio-ort-v$it.bilp" }
    )
    outputBilp.set(outFile)
}

tasks.register<ValidateAudioOrtBilpTask>("validateBilp") {
    bilpFile.set(packageBilp.flatMap { it.outputBilp })
}
