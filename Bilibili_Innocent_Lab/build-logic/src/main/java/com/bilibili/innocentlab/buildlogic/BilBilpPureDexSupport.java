// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilibili.innocentlab.buildlogic;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.EllipticCurve;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Pure-Java helpers for official pure-DEX {@code .bilp v2} packages (currently used by
 * {@code :plugins:comment-visibility}).
 *
 * <p>Signing key resolution, canonical signable digest ({@code bilp.sig.v1}) and envelope layout are
 * byte-for-byte compatible with the existing official media plugin packaging and
 * {@code PluginSignatureVerifier}; no new trust exception or signing algorithm is introduced.
 * DEX separation checks rely on {@link BilDexClassDefCheck} {@code class_defs} parsing rather than
 * raw byte substring matching. Pure Java SE + build-logic only (no Gradle/Groovy types), so host JVM
 * contract tests can load and exercise it directly.
 */
public final class BilBilpPureDexSupport {
    public static final String SIGNATURE_ENTRY = "META-INF/BILP_SIG.json";
    public static final String EXTERNAL_SIGNER_ENTRY = "META-INF/BILP_SIGNER.json";
    public static final String ENTRY_CLASS = "com.bilab.plugin.comment.visibility.CommentVisibilityPluginEntry";
    public static final String FACTORY_CLASS = "com.bilab.plugin.comment.visibility.CommentVisibilityPluginFactory";
    public static final String CAPABILITY_EVIDENCE = "host.comment.visibility_evidence";
    public static final String PAYLOAD_DEX_PATH =
            "payloads/host.comment.visibility_evidence/comment_visibility.dex";

    private static final String PLUGIN_API_PACKAGE_PREFIX = "com/bilab/plugin/api/";
    private static final String PLUGIN_API_DESCRIPTOR_PREFIX = "Lcom/bilab/plugin/api/";
    private static final String ENTRY_RELATIVE_PREFIX =
            "com/bilab/plugin/comment/visibility/CommentVisibilityPluginEntry";
    private static final String ENTRY_DESCRIPTOR =
            "Lcom/bilab/plugin/comment/visibility/CommentVisibilityPluginEntry;";
    private static final String ENTRY_INNER_DESCRIPTOR_PREFIX =
            "Lcom/bilab/plugin/comment/visibility/CommentVisibilityPluginEntry$";
    private static final String FACTORY_DESCRIPTOR =
            "Lcom/bilab/plugin/comment/visibility/CommentVisibilityPluginFactory;";
    private static final String EVIDENCE_DESCRIPTOR_PREFIX =
            "Lcom/bilab/plugin/comment/visibility/evidence/";
    private static final String SIGNING_INPUT_PREFIX = "bilp.sig.v1:";
    private static final String SHA256_HEX_REGEX = "[0-9a-f]{64}";
    private static final LocalDateTime FIXED_ZIP_TIMESTAMP = LocalDateTime.of(2026, 1, 1, 0, 0);

    private BilBilpPureDexSupport() {
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString().toLowerCase(Locale.ROOT);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** True only for the plugin entry class itself or its JVM inner classes ({@code Entry$...}). */
    public static boolean isRootEntryClassFile(String relativeClassFilePath) {
        if (relativeClassFilePath == null) return false;
        if (!relativeClassFilePath.endsWith(".class")) return false;
        if (relativeClassFilePath.equals(ENTRY_RELATIVE_PREFIX + ".class")) return true;
        return relativeClassFilePath.startsWith(ENTRY_RELATIVE_PREFIX + "$");
    }

    public static boolean isPluginApiClassFile(String relativeClassFilePath) {
        return relativeClassFilePath != null && relativeClassFilePath.startsWith(PLUGIN_API_PACKAGE_PREFIX);
    }

    public static File locateD8(File sdkDir) {
        File btDir = new File(sdkDir, "build-tools");
        File[] children = btDir.listFiles(File::isDirectory);
        if (children == null || children.length == 0) {
            throw new IllegalStateException("Unable to locate build-tools under " + sdkDir.getAbsolutePath());
        }
        List<File> sorted = new ArrayList<>(List.of(children));
        sorted.sort(Comparator.comparing(File::getName).reversed());
        for (File dir : sorted) {
            File jar = new File(dir, "lib/d8.jar");
            if (jar.isFile()) return jar;
        }
        throw new IllegalStateException("Unable to locate d8.jar under " + btDir.getAbsolutePath());
    }

    public static File locateAndroidJar(File sdkDir, int compileSdk) {
        File preferred = new File(sdkDir, "platforms/android-" + compileSdk + "/android.jar");
        if (preferred.isFile()) return preferred;
        File platforms = new File(sdkDir, "platforms");
        File[] dirs = platforms.listFiles(File::isDirectory);
        if (dirs != null) {
            List<File> sorted = new ArrayList<>(List.of(dirs));
            sorted.sort(Comparator.comparing(File::getName).reversed());
            for (File dir : sorted) {
                File jar = new File(dir, "android.jar");
                if (jar.isFile()) return jar;
            }
        }
        throw new IllegalStateException("Unable to locate android.jar under " + platforms.getAbsolutePath());
    }

    /**
     * Runs D8 on explicit {@code .class} inputs only. {@code libraryClasspath} entries are passed via
     * {@code --lib} for symbol resolution and are never dexed into the output shard.
     */
    public static void runD8(
            File d8Jar,
            List<File> libraryClasspath,
            List<File> inputClasses,
            File outDir
    ) throws IOException, InterruptedException {
        if (d8Jar == null || !d8Jar.isFile()) {
            throw new IllegalStateException("d8.jar not found: " + d8Jar);
        }
        if (inputClasses == null || inputClasses.isEmpty()) {
            throw new IllegalStateException("D8 requires non-empty input classes for " + outDir);
        }
        if (!outDir.isDirectory() && !outDir.mkdirs()) {
            throw new IllegalStateException("Unable to create D8 output dir: " + outDir);
        }
        boolean windows = File.separatorChar == '\\';
        File javaExe = new File(System.getProperty("java.home"), windows ? "bin/java.exe" : "bin/java");
        List<String> cmd = new ArrayList<>();
        cmd.add(javaExe.getAbsolutePath());
        cmd.add("-cp");
        cmd.add(d8Jar.getAbsolutePath());
        cmd.add("com.android.tools.r8.D8");
        cmd.add("--min-api");
        cmd.add("27");
        cmd.add("--output");
        cmd.add(outDir.getAbsolutePath());

        Set<String> seenLibs = new HashSet<>();
        if (libraryClasspath != null) {
            for (File lib : libraryClasspath) {
                if (lib == null || !lib.exists()) continue;
                String lower = lib.getName().toLowerCase(Locale.ROOT);
                boolean acceptable = lib.isDirectory()
                        || lower.endsWith(".jar")
                        || lower.endsWith(".zip")
                        || lower.endsWith(".dex");
                if (!acceptable) continue;
                String abs = lib.getAbsolutePath();
                if (seenLibs.add(abs)) {
                    cmd.add("--lib");
                    cmd.add(abs);
                }
            }
        }
        for (File cls : inputClasses) {
            cmd.add(cls.getAbsolutePath());
        }

        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        Process proc = pb.start();
        proc.getOutputStream().close();
        byte[] outputBytes = proc.getInputStream().readAllBytes();
        int code = proc.waitFor();
        String output = new String(outputBytes, StandardCharsets.UTF_8);
        if (code != 0) {
            throw new IllegalStateException("d8 failed (" + code + "):\n" + output);
        }
    }

    public static final class SigningMaterial {
        private final String keyId;
        private final String algorithm;
        private final PrivateKey privateKey;
        private final String publicKeySha256;

        public SigningMaterial(String keyId, String algorithm, PrivateKey privateKey, String publicKeySha256) {
            this.keyId = keyId;
            this.algorithm = algorithm;
            this.privateKey = privateKey;
            this.publicKeySha256 = publicKeySha256;
        }

        public String getKeyId() {
            return keyId;
        }

        public String getAlgorithm() {
            return algorithm;
        }

        public PrivateKey getPrivateKey() {
            return privateKey;
        }

        public String getPublicKeySha256() {
            return publicKeySha256;
        }
    }

    /**
     * Resolves signing material using the same PKCS8 / EC / Ed25519 / explicit-ephemeral rules as
     * official media plugins. Fails closed when no key is configured and ephemeral mode is off.
     */
    public static SigningMaterial resolveSigningMaterial(
            File signKeyFile,
            String signKeyPem,
            String signKeyId,
            String signAlgorithm,
            String signPublicKeySha256,
            boolean ephemeralTestKey
    ) throws GeneralSecurityException, IOException {
        String rawPem = null;
        if (signKeyFile != null && signKeyFile.isFile()) {
            rawPem = Files.readString(signKeyFile.toPath(), StandardCharsets.UTF_8);
        } else if (signKeyPem != null && !signKeyPem.isBlank()) {
            rawPem = signKeyPem;
        }

        if (rawPem != null) {
            String cleaned = rawPem
                    .replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "")
                    .replaceAll("\\s+", "");
            byte[] pkcs8 = Base64.getDecoder().decode(cleaned);
            PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(pkcs8);
            String explicitPubSha = null;
            if (signPublicKeySha256 != null && !signPublicKeySha256.trim().isEmpty()) {
                explicitPubSha = signPublicKeySha256.trim().toLowerCase(Locale.ROOT);
                if (!explicitPubSha.matches(SHA256_HEX_REGEX)) {
                    throw new IllegalArgumentException("Invalid signPublicKeySha256 format");
                }
            }
            String requestedAlg = signAlgorithm.trim();
            if (requestedAlg.equalsIgnoreCase("Ed25519")) {
                PrivateKey edPriv = KeyFactory.getInstance("Ed25519").generatePrivate(spec);
                String pubSha = explicitPubSha != null ? explicitPubSha : extractPublicKeySha(edPriv);
                return new SigningMaterial(signKeyId, "Ed25519", edPriv, pubSha);
            }
            try {
                KeyFactory kf = KeyFactory.getInstance("EC");
                PrivateKey priv = kf.generatePrivate(spec);
                String pubSha = explicitPubSha != null ? explicitPubSha : extractPublicKeySha(priv);
                return new SigningMaterial(signKeyId, "SHA256withECDSA", priv, pubSha);
            } catch (GeneralSecurityException | IllegalArgumentException ecFailure) {
                PrivateKey edPriv = KeyFactory.getInstance("Ed25519").generatePrivate(spec);
                String pubSha = explicitPubSha != null ? explicitPubSha : extractPublicKeySha(edPriv);
                return new SigningMaterial(signKeyId, "Ed25519", edPriv, pubSha);
            }
        }

        if (!ephemeralTestKey) {
            throw new IllegalStateException(
                    "Missing BILP signing key. Provide BILP_SIGN_KEY_PEM / -Pbilp.signKeyPath or -Pbilp.ephemeralTestKey=true"
            );
        }
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = kpg.generateKeyPair();
        return new SigningMaterial(
                "ephemeral-test-ecdsa",
                "SHA256withECDSA",
                kp.getPrivate(),
                sha256Hex(kp.getPublic().getEncoded())
        );
    }

    private static String extractPublicKeySha(PrivateKey privateKey) throws GeneralSecurityException {
        if (privateKey instanceof ECPrivateKey ecPrivateKey) {
            ECParameterSpec params = ecPrivateKey.getParams();
            byte[] pubBytes = deriveEcPublicKeyEncoded(ecPrivateKey.getS(), params);
            if (pubBytes != null) return sha256Hex(pubBytes);
        }
        throw new IllegalStateException(
                "Unable to derive publicKeySha256 automatically; pass -Pbilp.signPublicKeySha256 or use EC PKCS8 key"
        );
    }

    private static byte[] deriveEcPublicKeyEncoded(BigInteger s, ECParameterSpec params)
            throws GeneralSecurityException {
        ECPoint q = multiplyEcPoint(params.getGenerator(), s, params.getCurve());
        KeyFactory kf = KeyFactory.getInstance("EC");
        return kf.generatePublic(new ECPublicKeySpec(q, params)).getEncoded();
    }

    private static ECPoint multiplyEcPoint(ECPoint point, BigInteger k, EllipticCurve curve) {
        if (k.signum() < 0) throw new IllegalArgumentException("EC scalar must be non-negative");
        ECPoint result = ECPoint.POINT_INFINITY;
        ECPoint current = point;
        BigInteger scalar = k;
        while (scalar.signum() > 0) {
            if (scalar.testBit(0)) {
                result = addEcPoint(result, current, curve);
            }
            current = addEcPoint(current, current, curve);
            scalar = scalar.shiftRight(1);
        }
        return result;
    }

    private static ECPoint addEcPoint(ECPoint p1, ECPoint p2, EllipticCurve curve) {
        if (p1.equals(ECPoint.POINT_INFINITY)) return p2;
        if (p2.equals(ECPoint.POINT_INFINITY)) return p1;
        BigInteger p = ((ECFieldFp) curve.getField()).getP();
        BigInteger a = curve.getA();
        BigInteger three = BigInteger.valueOf(3L);
        BigInteger two = BigInteger.valueOf(2L);
        BigInteger lambda;
        if (p1.getAffineX().equals(p2.getAffineX())) {
            if (p1.getAffineY().equals(BigInteger.ZERO)
                    || p1.getAffineY().subtract(p2.getAffineY()).mod(p).signum() != 0) {
                return ECPoint.POINT_INFINITY;
            }
            BigInteger num = three.multiply(p1.getAffineX().pow(2)).add(a).mod(p);
            BigInteger den = two.multiply(p1.getAffineY()).modInverse(p);
            lambda = num.multiply(den).mod(p);
        } else {
            BigInteger num = p2.getAffineY().subtract(p1.getAffineY()).mod(p);
            BigInteger den = p2.getAffineX().subtract(p1.getAffineX()).mod(p);
            lambda = num.multiply(den.modInverse(p)).mod(p);
        }
        BigInteger x3 = lambda.pow(2).subtract(p1.getAffineX()).subtract(p2.getAffineX()).mod(p);
        BigInteger y3 = lambda.multiply(p1.getAffineX().subtract(x3)).subtract(p1.getAffineY()).mod(p);
        return new ECPoint(x3, y3);
    }

    /**
     * Canonical {@code .bilp v2} signable digest identical to
     * {@code BilpPackageVerifier.computeSignableDigest}: all entries except
     * {@value #SIGNATURE_ENTRY}, sorted by UTF-16 code unit order.
     */
    public static String computeSignableDigest(Map<String, byte[]> entries) {
        TreeMap<String, byte[]> sorted = new TreeMap<>();
        for (Map.Entry<String, byte[]> e : entries.entrySet()) {
            if (!SIGNATURE_ENTRY.equals(e.getKey())) {
                sorted.put(e.getKey(), e.getValue());
            }
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(sorted.size());
            for (Map.Entry<String, byte[]> e : sorted.entrySet()) {
                byte[] nameBytes = e.getKey().getBytes(StandardCharsets.UTF_8);
                out.writeInt(nameBytes.length);
                out.write(nameBytes);
                out.writeLong(e.getValue().length);
                byte[] shaBytes = sha256Hex(e.getValue()).getBytes(StandardCharsets.US_ASCII);
                out.writeInt(shaBytes.length);
                out.write(shaBytes);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to encode canonical signable digest", e);
        }
        return sha256Hex(baos.toByteArray());
    }

    public static String signEnvelope(SigningMaterial material, String signableDigest)
            throws GeneralSecurityException {
        Signature signer = Signature.getInstance(material.getAlgorithm());
        signer.initSign(material.getPrivateKey());
        signer.update((SIGNING_INPUT_PREFIX + signableDigest).getBytes(StandardCharsets.UTF_8));
        byte[] signature = signer.sign();
        String sigB64 = Base64.getEncoder().encodeToString(signature);
        return "{\"schemaVersion\":1"
                + ",\"keyId\":\"" + escapeJson(material.getKeyId()) + "\""
                + ",\"algorithm\":\"" + escapeJson(material.getAlgorithm()) + "\""
                + ",\"payloadSha256\":\"" + signableDigest + "\""
                + ",\"signature\":\"" + sigB64 + "\""
                + ",\"publicKeySha256\":\"" + material.getPublicKeySha256().toLowerCase(Locale.ROOT) + "\""
                + "}";
    }

    private static String escapeJson(String raw) {
        StringBuilder sb = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    /** Deterministic ZIP writer: sorted entry names and fixed timestamp. */
    public static void writeDeterministicZip(File target, Map<String, byte[]> entries) throws IOException {
        File parent = target.getParentFile();
        if (parent != null) parent.mkdirs();
        Map<String, byte[]> sorted = new TreeMap<>(entries);
        try (ZipOutputStream zos = new ZipOutputStream(
                new BufferedOutputStream(new FileOutputStream(target)))) {
            for (Map.Entry<String, byte[]> e : sorted.entrySet()) {
                ZipEntry ze = new ZipEntry(e.getKey());
                ze.setTimeLocal(FIXED_ZIP_TIMESTAMP);
                zos.putNextEntry(ze);
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
    }

    /**
     * Verifies DEX {@code class_defs} layout for the split comment-visibility package:
     * - neither shard defines any {@code :plugin-api} class (and both have non-empty, valid class_defs);
     * - root DEX defines only {@code CommentVisibilityPluginEntry} and its inner classes;
     * - payload DEX defines {@code CommentVisibilityPluginFactory} and evidence runtime classes,
     *   never the root entry classes, with disjoint class sets across shards.
     */
    public static void verifyCommentVisibilityDexLayout(byte[] rootDex, byte[] payloadDex) {
        BilDexClassDefCheck.verifyNoDefinedPackagePrefix(
                rootDex, "classes.dex", PLUGIN_API_DESCRIPTOR_PREFIX);
        BilDexClassDefCheck.verifyNoDefinedPackagePrefix(
                payloadDex, PAYLOAD_DEX_PATH, PLUGIN_API_DESCRIPTOR_PREFIX);

        Set<String> rootDefined = BilDexClassDefCheck.readDefinedClassDescriptors(rootDex, "classes.dex");
        if (!rootDefined.contains(ENTRY_DESCRIPTOR)) {
            throw new IllegalStateException("Root classes.dex class_defs missing required entry " + ENTRY_CLASS);
        }
        for (String descriptor : rootDefined) {
            if (!descriptor.equals(ENTRY_DESCRIPTOR) && !descriptor.startsWith(ENTRY_INNER_DESCRIPTOR_PREFIX)) {
                throw new IllegalStateException(
                        "Root classes.dex must define only CommentVisibilityPluginEntry and its inner classes, found: "
                                + descriptor);
            }
        }

        Set<String> payloadDefined = BilDexClassDefCheck.readDefinedClassDescriptors(payloadDex, PAYLOAD_DEX_PATH);
        if (!payloadDefined.contains(FACTORY_DESCRIPTOR)) {
            throw new IllegalStateException("Payload DEX class_defs missing required factory " + FACTORY_CLASS);
        }
        boolean hasEvidenceClass = false;
        for (String descriptor : payloadDefined) {
            if (descriptor.equals(ENTRY_DESCRIPTOR) || descriptor.startsWith(ENTRY_INNER_DESCRIPTOR_PREFIX)) {
                throw new IllegalStateException("Payload DEX must not define root entry classes: " + descriptor);
            }
            if (descriptor.startsWith(EVIDENCE_DESCRIPTOR_PREFIX)) {
                hasEvidenceClass = true;
            }
        }
        if (!hasEvidenceClass) {
            throw new IllegalStateException(
                    "Payload DEX must define evidence runtime classes under com.bilab.plugin.comment.visibility.evidence");
        }
        Set<String> overlap = new HashSet<>(rootDefined);
        overlap.retainAll(payloadDefined);
        if (!overlap.isEmpty()) {
            throw new IllegalStateException("Root and payload DEX define overlapping classes: " + overlap);
        }
    }
}
