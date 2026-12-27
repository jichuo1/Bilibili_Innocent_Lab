import com.bilibili.innocentlab.buildlogic.BilDexClassDefCheck
import com.bilibili.innocentlab.buildlogic.BilMediaElf16KbCheck
import org.gradle.api.DefaultTask
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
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
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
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
    namespace = "com.bilab.plugin.frame.rife"
    compileSdk {
        version = release(providers.gradleProperty("project.android.compileSdk").get().toInt()) {
            minorApiLevel = 2
        }
    }
    buildToolsVersion = "37.0.0"
    ndkVersion = "30.0.16248370"

    defaultConfig {
        minSdk = providers.gradleProperty("project.android.minSdk").get().toInt()
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_static"
            }
        }
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.1.2"
            val checkoutKey = MessageDigest.getInstance("SHA-256").digest(projectDir.canonicalPath.toByteArray())
                .take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
            buildStagingDirectory = File(gradle.gradleUserHomeDir, "caches/innocent-lab-plugin-native/$checkoutKey")
        }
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
    implementation(platform(libs.meguviz.bom))
    implementation(libs.meguviz.media)
    testImplementation(project(":plugin-api"))
    testImplementation(libs.junit)
}

val mediaNativeSources = configurations.create("mediaNativeSources") {
    isCanBeConsumed = false
    isTransitive = false
}
val mediaRelease = libs.meguviz.media.get()
dependencies.add(
    mediaNativeSources.name,
    mapOf(
        "group" to mediaRelease.module.group,
        "name" to mediaRelease.module.name,
        "version" to mediaRelease.versionConstraint.requiredVersion,
        "classifier" to "sources",
        "ext" to "jar"
    )
)
val qcomSourcesDir = layout.buildDirectory.dir("intermediates/meguviz-qcom-source")
val stageQcomSources = tasks.register<Copy>("stageQcomSources") {
    from(mediaNativeSources)
    into(qcomSourcesDir)
    rename { "media-sources.jar" }
}
tasks.configureEach {
    if (name.startsWith("configureCMake") || name.startsWith("buildCMake") || name.startsWith("generateJsonModel")) {
        dependsOn(stageQcomSources)
    }
}

androidComponents.onVariants { variant ->
    variant.externalNativeBuild?.arguments?.add(
        qcomSourcesDir.map {
            "-DBIL_MEDIA_SOURCE_ARCHIVE=${it.file("media-sources.jar").asFile.invariantSeparatorsPath}"
        }
    )
}

abstract class PackageFrameRifeBilpTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val compiledClassesDirs: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val nativeLibsDirs: ConfigurableFileCollection

    @get:Classpath
    abstract val mediaAarFiles: ConfigurableFileCollection

    @get:Classpath
    abstract val d8Libraries: ConfigurableFileCollection

    @get:Input
    abstract val sdkDirectoryPath: Property<String>

    @get:Input
    abstract val pluginVersionCode: Property<Int>

    @get:Input
    abstract val pluginVersionName: Property<String>

    @get:InputDirectory
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val modelDir: DirectoryProperty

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
        val aar = mediaAarFiles.files.singleOrNull { it.extension.equals("aar", ignoreCase = true) }
            ?: error("Expected single meguviz-media AAR, got: ${mediaAarFiles.files}")
        check(sha256Hex(aar.readBytes()) == PINNED_MEDIA_AAR_SHA256) {
            "meguviz-media AAR digest mismatch against pinned 1.2.3"
        }

        val workDir = temporaryDir.apply {
            deleteRecursively()
            mkdirs()
        }
        val entryClassesDir = File(workDir, "entry-classes").apply { mkdirs() }
        val qcomClassesDir = File(workDir, "qcom-classes").apply { mkdirs() }
        val rifeClassesDir = File(workDir, "rife-classes").apply { mkdirs() }
        val entryOutDir = File(workDir, "entry-dex").apply { mkdirs() }
        val qcomOutDir = File(workDir, "qcom-dex").apply { mkdirs() }
        val rifeOutDir = File(workDir, "rife-dex").apply { mkdirs() }

        for (dir in compiledClassesDirs.files) {
            if (!dir.isDirectory) continue
            dir.walkTopDown().filter { it.isFile && it.extension == "class" }.forEach { cls ->
                val rel = cls.relativeTo(dir).invariantSeparatorsPath
                if (rel.startsWith("com/bilab/plugin/api/")) return@forEach
                val targetRoot = when {
                    rel == "com/bilab/plugin/frame/rife/FrameRifePluginEntry.class" ||
                        rel.startsWith("com/bilab/plugin/frame/rife/FrameRifePluginEntry$") -> entryClassesDir
                    rel.startsWith("com/bilab/plugin/frame/rife/FrameQcomPluginFactory") ||
                        rel.startsWith("com/bilab/plugin/frame/rife/FrameWindowGeometryNative") -> qcomClassesDir
                    else -> rifeClassesDir
                }
                val dst = File(targetRoot, rel)
                dst.parentFile.mkdirs()
                cls.copyTo(dst, overwrite = true)
            }
        }

        val qcomMediaJar = File(workDir, "qcom-media-classes.jar")
        val rifeMediaJar = File(workDir, "rife-media-classes.jar")
        val rifeSos = mutableListOf<Triple<String, String, ByteArray>>()
        ZipFile(aar).use { zip ->
            val classesEntry = requireNotNull(zip.getEntry("classes.jar")) { "Missing classes.jar in meguviz-media AAR" }
            ZipOutputStream(qcomMediaJar.outputStream().buffered()).use { qOut ->
                ZipOutputStream(rifeMediaJar.outputStream().buffered()).use { rOut ->
                    ZipInputStream(zip.getInputStream(classesEntry).buffered()).use { inner ->
                        while (true) {
                            val e = inner.nextEntry ?: break
                            if (!e.isDirectory && e.name.endsWith(".class") &&
                                !e.name.startsWith("com/bilab/plugin/api/")
                            ) {
                                val bytes = inner.readAllBytes()
                                rOut.putNextEntry(ZipEntry(e.name))
                                rOut.write(bytes)
                                rOut.closeEntry()
                                if (isQcomMediaClass(e.name)) {
                                    qOut.putNextEntry(ZipEntry(e.name))
                                    qOut.write(bytes)
                                    qOut.closeEntry()
                                }
                            }
                            inner.closeEntry()
                        }
                    }
                }
            }
            for (abi in SUPPORTED_ABIS) {
                val entry = requireNotNull(zip.getEntry("jni/$abi/$LIB_RIFE")) {
                    "Missing jni/$abi/$LIB_RIFE in meguviz-media AAR"
                }
                val bytes = zip.getInputStream(entry).use { it.readAllBytes() }
                verifySoAlignment(abi, LIB_RIFE, bytes)
                rifeSos += Triple(abi, LIB_RIFE, bytes)
            }
        }

        val qcomSos = mutableListOf<Triple<String, String, ByteArray>>()
        for (abi in SUPPORTED_ABIS) {
            for (soName in listOf(LIB_QCOM, LIB_WINDOW)) {
                val found = nativeLibsDirs.files.asSequence()
                    .flatMap { root -> root.walkTopDown() }
                    .firstOrNull { file ->
                        file.isFile &&
                            file.name == soName &&
                            file.parentFile?.name == abi
                    } ?: error("Missing built $abi/$soName in $nativeLibsDirs")
                val bytes = found.readBytes()
                verifySoAlignment(abi, soName, bytes)
                qcomSos += Triple(abi, soName, bytes)
            }
        }

        val entryInputs = entryClassesDir.walkTopDown().filter { it.isFile && it.extension == "class" }.toList()
        val qcomInputs = qcomClassesDir.walkTopDown().filter { it.isFile && it.extension == "class" }.toList() + qcomMediaJar
        val rifeInputs = rifeClassesDir.walkTopDown().filter { it.isFile && it.extension == "class" }.toList() + rifeMediaJar
        check(entryInputs.isNotEmpty() && qcomInputs.size > 1 && rifeInputs.size > 1) {
            "Incomplete compiled classes for frame-rife packaging"
        }

        val classpathLibs = listOf(androidJar) + d8Libraries.files.filter { it.exists() && it != aar }
        runD8(d8Tool, classpathLibs, entryInputs, entryOutDir)
        runD8(d8Tool, classpathLibs, qcomInputs, qcomOutDir)
        runD8(d8Tool, classpathLibs, rifeInputs, rifeOutDir)

        val rootDex = File(entryOutDir, "classes.dex").readBytes()
        val qcomDex = File(qcomOutDir, "classes.dex").readBytes()
        val rifeDex = File(rifeOutDir, "classes.dex").readBytes()

        val paramBytes = resolveModelFile(workDir, PARAM_NAME, PINNED_PARAM_SIZE, PINNED_PARAM_SHA256)
        val weightsBytes = resolveModelFile(workDir, WEIGHTS_NAME, PINNED_WEIGHTS_SIZE, PINNED_WEIGHTS_SHA256)

        val entries = linkedMapOf<String, ByteArray>()
        val payloadEntriesJson = mutableListOf<String>()

        fun addPayload(path: String, capId: String, abi: String?, kind: String, data: ByteArray) {
            entries[path] = data
            val sha = sha256Hex(data)
            val abiField = if (abi != null) "\"abi\":\"$abi\"," else ""
            payloadEntriesJson += """{"path":"$path","capabilityId":"$capId",$abiField"kind":"$kind","size":${data.size},"sha256":"$sha"}"""
        }

        entries["classes.dex"] = rootDex
        // Capability 1: QCOM + window geometry (zero RIFE weight extraction)
        addPayload("payloads/$CAP_FRAME_QCOM/frame_qcom.dex", CAP_FRAME_QCOM, null, "DEX", qcomDex)
        for ((abi, soName, soBytes) in qcomSos) {
            addPayload("payloads/$CAP_FRAME_QCOM/$abi/$soName", CAP_FRAME_QCOM, abi, "NATIVE_LIB", soBytes)
        }
        // Capability 2: RIFE NCNN inference + weights
        addPayload("payloads/$CAP_FRAME_RIFE/frame_rife.dex", CAP_FRAME_RIFE, null, "DEX", rifeDex)
        for ((abi, soName, soBytes) in rifeSos) {
            addPayload("payloads/$CAP_FRAME_RIFE/$abi/$soName", CAP_FRAME_RIFE, abi, "NATIVE_LIB", soBytes)
        }
        addPayload("payloads/$CAP_FRAME_RIFE/common/$PARAM_NAME", CAP_FRAME_RIFE, null, "MODEL_ASSET", paramBytes)
        addPayload("payloads/$CAP_FRAME_RIFE/common/$WEIGHTS_NAME", CAP_FRAME_RIFE, null, "MODEL_ASSET", weightsBytes)

        entries["payload-index.json"] = """{"formatVersion":2,"entries":[${payloadEntriesJson.joinToString(",")}]}"""
            .toByteArray(Charsets.UTF_8)

        val (keyId, algorithm, privateKey, pubSha256) = resolveSigningKey()
        val vCode = pluginVersionCode.get()
        val vName = pluginVersionName.get()
        check(vCode >= MIN_PLUGIN_VERSION_CODE) {
            "frame-rife RIFE v4.22 Lite requires versionCode >= $MIN_PLUGIN_VERSION_CODE, got $vCode"
        }
        val manifestJson = """{"id":"$PLUGIN_ID","versionCode":$vCode,"versionName":"$vName","displayName":"$PLUGIN_DISPLAY_NAME","tier":"SIGNED_CODE","minApiLevel":$PLUGIN_MIN_API_LEVEL,"maxApiLevel":$PLUGIN_MAX_API_LEVEL,"minHostVersionCode":$PLUGIN_MIN_HOST_VERSION_CODE,"permissions":["L2_ADAPT_AND_HOOK","L3_NATIVE_OR_PRIVILEGED"],"entryClass":"com.bilab.plugin.frame.rife.FrameRifePluginEntry","publicKeySha256":"$pubSha256","targetProcesses":["MAIN","IJK_SERVICE"]}"""
            .toByteArray(Charsets.UTF_8)
        entries["manifest.json"] = manifestJson

        val signableDigest = computeSignableDigest(entries)
        entries["META-INF/BILP_SIG.json"] = signEnvelope(keyId, algorithm, signableDigest, privateKey, pubSha256)
            .toByteArray(Charsets.UTF_8)

        val target = outputBilp.get().asFile
        target.parentFile.mkdirs()
        val fixedTime = LocalDateTime.of(2026, 1, 1, 0, 0)
        ZipOutputStream(target.outputStream().buffered()).use { zos ->
            for (name in entries.keys.sorted()) {
                val data = entries.getValue(name)
                zos.putNextEntry(ZipEntry(name).apply { setTimeLocal(fixedTime) })
                zos.write(data)
                zos.closeEntry()
            }
        }
        logger.lifecycle("Built signed .bilp v2 frame-rife: ${target.absolutePath} (${target.length()} bytes)")
    }

    private fun resolveModelFile(workDir: File, fileName: String, expectedSize: Long, expectedSha: String): ByteArray {
        val localDir = modelDir.orNull?.asFile
        if (localDir != null) {
            val file = File(localDir, fileName)
            check(file.isFile && file.length() == expectedSize && sha256Hex(file.readBytes()) == expectedSha) {
                "Invalid local RIFE model file: ${file.absolutePath}"
            }
            return file.readBytes()
        }
        check(allowModelDownload.get()) {
            "RIFE model files missing. Pass -Pbilp.rifeModelDir=<dir> or -Pbilp.allowModelDownload=true"
        }
        val url = "$RIFE_MODEL_BASE_URL$fileName"
        val conn = URI.create(url).toURL().openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        conn.instanceFollowRedirects = true
        val bytes = conn.inputStream.use { it.readAllBytes() }
        check(bytes.size.toLong() == expectedSize && sha256Hex(bytes) == expectedSha) {
            "Downloaded $fileName digest or size mismatch"
        }
        File(workDir, fileName).writeBytes(bytes)
        return bytes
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
                val pubSha = checkNotNull(explicitPubSha) {
                    "Ed25519 signing requires -Pbilp.signPublicKeySha256 / BILP_SIGN_PUBLIC_KEY_SHA256"
                }
                return SigningMaterial(signKeyId.get(), "Ed25519", edPriv, pubSha)
            }
            val ecPair = runCatching {
                val kf = KeyFactory.getInstance("EC")
                val priv = kf.generatePrivate(spec) as ECPrivateKey
                SigningMaterial(signKeyId.get(), "SHA256withECDSA", priv, explicitPubSha ?: deriveEcPubSha(priv))
            }.getOrNull()
            if (ecPair != null) return ecPair
            val edPriv = KeyFactory.getInstance("Ed25519").generatePrivate(spec)
            val pubSha = checkNotNull(explicitPubSha) {
                "Ed25519 signing requires -Pbilp.signPublicKeySha256 / BILP_SIGN_PUBLIC_KEY_SHA256"
            }
            return SigningMaterial(signKeyId.get(), "Ed25519", edPriv, pubSha)
        }
        check(ephemeralTestKey.get()) {
            "Missing BILP signing key. Provide BILP_SIGN_KEY_PEM / -Pbilp.signKeyPath or -Pbilp.ephemeralTestKey=true"
        }
        val kpg = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val kp = kpg.generateKeyPair()
        return SigningMaterial("ephemeral-test-ecdsa", "SHA256withECDSA", kp.private, sha256Hex(kp.public.encoded))
    }

    private fun deriveEcPubSha(priv: ECPrivateKey): String {
        val params = priv.params
        val field = params.curve.field as ECFieldFp
        val p = field.p
        val a = params.curve.a
        fun add(p1: ECPoint, p2: ECPoint): ECPoint {
            if (p1 == ECPoint.POINT_INFINITY) return p2
            if (p2 == ECPoint.POINT_INFINITY) return p1
            val lambda = if (p1.affineX == p2.affineX) {
                if (p1.affineY != p2.affineY || p1.affineY == BigInteger.ZERO) {
                    return ECPoint.POINT_INFINITY
                }
                BigInteger.valueOf(3).multiply(p1.affineX.pow(2)).add(a).mod(p)
                    .multiply(BigInteger.valueOf(2).multiply(p1.affineY).modInverse(p)).mod(p)
            } else {
                p2.affineY.subtract(p1.affineY).mod(p)
                    .multiply(p2.affineX.subtract(p1.affineX).modInverse(p)).mod(p)
            }
            val x3 = lambda.pow(2).subtract(p1.affineX).subtract(p2.affineX).mod(p)
            val y3 = lambda.multiply(p1.affineX.subtract(x3)).subtract(p1.affineY).mod(p)
            return ECPoint(x3, y3)
        }
        var res = ECPoint.POINT_INFINITY
        var cur = params.generator
        var k = priv.s
        while (k.signum() > 0) {
            if (k.testBit(0)) res = add(res, cur)
            cur = add(cur, cur)
            k = k.shiftRight(1)
        }
        val pub = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(res, params))
        return sha256Hex(pub.encoded)
    }

    companion object {
        private const val PLUGIN_ID = "com.bilab.plugin.frame.rife"
        private const val PLUGIN_DISPLAY_NAME = "QCOM & RIFE v4.22 Lite Frame Interpolation"
        private const val MIN_PLUGIN_VERSION_CODE = 6
        private const val PLUGIN_MIN_API_LEVEL = 2
        private const val PLUGIN_MAX_API_LEVEL = 2
        private const val PLUGIN_MIN_HOST_VERSION_CODE = 1L
        private const val CAP_FRAME_QCOM = "host.media.frame_qcom"
        private const val CAP_FRAME_RIFE = "host.media.frame_interpolation"
        private const val LIB_QCOM = "libmeguviz_qcom_motion.so"
        private const val LIB_WINDOW = "libbil_frame_window.so"
        private const val LIB_RIFE = "libmeguviz_media_rife_ncnn.so"
        private const val PARAM_NAME = "flownet.param"
        private const val WEIGHTS_NAME = "flownet.bin"
        private const val PINNED_PARAM_SIZE = 28965L
        private const val PINNED_PARAM_SHA256 = "091119e19a5891a5477de8f90b3c9e979baece5ee57c27d4e4138a6cc2552cc3"
        private const val PINNED_WEIGHTS_SIZE = 9759728L
        private const val PINNED_WEIGHTS_SHA256 = "792da5d62937199886bf8bb781ab8e0eddf663854d57e4a43cd7b32e4e81b29b"
        private const val PINNED_MEDIA_AAR_SHA256 = "1370bf88b0b80e226acf38b24e246104f403539cf964cfe102565c30fa19c154"
        private const val RIFE_MODEL_BASE_URL =
            "https://raw.githubusercontent.com/nihui/rife-ncnn-vulkan/ad851b02847f180dc63b0c04dc1ac381196f7736/models/rife-v4.22-lite/"
        private val SUPPORTED_ABIS = listOf("arm64-v8a", "armeabi-v7a")
        private val QCOM_CLASS_PREFIXES = listOf(
            "io/github/jichuo1/meguviz/media/QcomMotionNative",
            "io/github/jichuo1/meguviz/media/QcomCandidateField",
            "io/github/jichuo1/meguviz/media/RenderSourceFences",
            "io/github/jichuo1/meguviz/media/CompactLumaReadback",
            "io/github/jichuo1/meguviz/media/DeferredAhbClose",
            "io/github/jichuo1/meguviz/media/GlesMotionWarp",
            "io/github/jichuo1/meguviz/media/WindowBackend"
        )

        private fun isQcomMediaClass(entryName: String): Boolean =
            QCOM_CLASS_PREFIXES.any { prefix ->
                entryName == "$prefix.class" || entryName.startsWith("$prefix$")
            }

        private fun verifySoAlignment(abi: String, name: String, bytes: ByteArray) {
            if (abi == "arm64-v8a") {
                BilMediaElf16KbCheck.verifyElf64PageAlignment(bytes, "frame-rife:$abi/$name")
            } else {
                BilMediaElf16KbCheck.verifyElf32PageAlignment(bytes, "frame-rife:$abi/$name")
            }
        }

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

abstract class ValidateFrameRifeBilpTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val bilpFile: RegularFileProperty

    @TaskAction
    fun validate() {
        val file = bilpFile.get().asFile
        check(file.isFile && file.length() > 0L) { "Missing .bilp output: ${file.absolutePath}" }
        ZipFile(file).use { zip ->
            val entries = zip.entries().asSequence().map { it.name to zip.getInputStream(it).use { s -> s.readAllBytes() } }.toMap()
            check("manifest.json" in entries && "payload-index.json" in entries && "META-INF/BILP_SIG.json" in entries)
            check("META-INF/BILP_SIGNER.json" !in entries)
            val manifest = entries.getValue("manifest.json").toString(Charsets.UTF_8)
            check(manifest.contains("\"minApiLevel\":2") && manifest.contains("\"maxApiLevel\":2") && manifest.contains("\"minHostVersionCode\":1")) {
                "frame-rife manifest API/host compatibility fields drifted: $manifest"
            }
            check(manifest.contains("\"displayName\":\"QCOM & RIFE v4.22 Lite Frame Interpolation\"")) {
                "frame-rife manifest displayName drifted: $manifest"
            }
            val versionCode = Regex("\"versionCode\":([0-9]+)").find(manifest)?.groupValues?.get(1)?.toIntOrNull()
                ?: error("Missing versionCode in frame-rife manifest")
            check(versionCode >= 6) { "frame-rife versionCode must be >= 6 for RIFE v4.22 Lite, got $versionCode" }
            val rootDex = entries["classes.dex"]?.toString(Charsets.ISO_8859_1) ?: error("Missing classes.dex")
            check(!rootDex.contains("Lio/github/jichuo1/meguviz/media/")) { "Root classes.dex leaked MeguvizMedia" }
            val qcomDex = entries["payloads/host.media.frame_qcom/frame_qcom.dex"]?.toString(Charsets.ISO_8859_1)
                ?: error("Missing frame_qcom.dex")
            check(!qcomDex.contains("Lio/github/jichuo1/meguviz/media/MediaNative;")) { "QCOM DEX leaked RIFE MediaNative" }
            check(!qcomDex.contains("Lio/github/jichuo1/meguviz/media/AndroidMediaSession;")) { "QCOM DEX leaked AndroidMediaSession" }
            check(entries.keys.none { it.startsWith("payloads/host.media.frame_qcom/") && it.endsWith("libmeguviz_media_rife_ncnn.so") })
            check(entries.keys.none { it.startsWith("payloads/host.media.frame_interpolation/") && it.endsWith("libmeguviz_qcom_motion.so") })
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
            for (abi in listOf("arm64-v8a", "armeabi-v7a")) {
                check("payloads/host.media.frame_qcom/$abi/libmeguviz_qcom_motion.so" in entries)
                check("payloads/host.media.frame_qcom/$abi/libbil_frame_window.so" in entries)
                check("payloads/host.media.frame_interpolation/$abi/libmeguviz_media_rife_ncnn.so" in entries)
            }
            check("payloads/host.media.frame_interpolation/frame_rife.dex" in entries)
            check("payloads/host.media.frame_interpolation/common/flownet.param" in entries)
            check("payloads/host.media.frame_interpolation/common/flownet.bin" in entries)
        }
        logger.lifecycle("Validated .bilp v2 frame-rife: ${file.name}")
    }
}

val packageBilp = tasks.register<PackageFrameRifeBilpTask>("packageBilp") {
    sdkDirectoryPath.set(androidComponents.sdkComponents.sdkDirectory.map { it.asFile.absolutePath })
    pluginVersionCode.set(providers.gradleProperty("bilp.versionCode").map { it.toInt() }.orElse(6))
    pluginVersionName.set(providers.gradleProperty("bilp.versionName").orElse("1.1.0"))
    val releaseCompile = configurations.named("releaseCompileClasspath")
    val releaseRuntime = configurations.named("releaseRuntimeClasspath")
    mediaAarFiles.from(
        releaseRuntime.map { cfg ->
            cfg.incoming.artifactView {
                attributes.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "aar")
                componentFilter { id ->
                    id is ModuleComponentIdentifier &&
                        id.group == mediaRelease.module.group &&
                        id.module == mediaRelease.module.name
                }
            }.files
        }
    )
    d8Libraries.from(releaseCompile)
    compiledClassesDirs.from(
        tasks.named("compileReleaseKotlin").map { (it as org.jetbrains.kotlin.gradle.tasks.KotlinCompile).destinationDirectory }
    )
    nativeLibsDirs.from(tasks.named("mergeReleaseNativeLibs"))
    providers.gradleProperty("bilp.rifeModelDir").orNull?.let { modelDir.set(file(it)) }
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
    outputBilp.set(layout.buildDirectory.file(pluginVersionName.map { "outputs/bilp/bilab-frame-rife-v$it.bilp" }))
}

tasks.register<ValidateFrameRifeBilpTask>("validateBilp") {
    bilpFile.set(packageBilp.flatMap { it.outputBilp })
}
