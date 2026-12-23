// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.innocentlab.buildlogic;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.ConstantPool;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.MethodHandleEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ConstantDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * JDK 25 Class-File API (JEP 484) bytecode guard for pure-JVM shared modules packaged into Android `:app`.
 *
 * <p>Modules compiled with {@code org.jetbrains.kotlin.jvm} against JDK 25 ({@code :plugin-api},
 * {@code :core-settings-schema}, {@code :core-agent-protocol}) see the full JDK 25 stdlib at compile time,
 * whereas `:app` targets {@code minSdk = 27} without {@code coreLibraryDesugaring} and disables
 * {@code lint.checkDependencies}. This guard parses the emitted {@code .class} files with zero external
 * bytecode dependencies and fails closed when a JDK 9–25 class or method unavailable on Android API 27
 * is referenced.
 */
public final class BilJvmAndroidApiGuard {

    public record Violation(
            String source,
            String ownerClass,
            String location,
            String target,
            String reason
    ) {
        public String format() {
            return source + " [" + ownerClass + "#" + location + "] -> " + target + " (" + reason + ")";
        }
    }

    private record RuleKey(String owner, String name) {
    }

    private record ExactRuleKey(String owner, String name, String descriptor) {
    }

    private static final List<Map.Entry<String, String>> FORBIDDEN_CLASS_PREFIXES = List.of(
            Map.entry("java/lang/foreign/", "JDK 22 FFM API unavailable on Android ART"),
            Map.entry("java/lang/classfile/", "JDK 24 Class-File API unavailable on Android ART"),
            Map.entry("java/net/http/", "JDK 11 HttpClient unavailable on Android ART"),
            Map.entry("java/lang/module/", "JDK 9 JPMS API unavailable on Android ART"),
            Map.entry("java/lang/ScopedValue", "JDK 25 ScopedValue unavailable on Android ART"),
            Map.entry("java/lang/StableValue", "JDK 25 StableValue unavailable on Android ART"),
            Map.entry("java/lang/StackWalker", "JDK 9 StackWalker requires Android API 34+ (minSdk 27)"),
            Map.entry("java/lang/Thread$Builder", "JDK 21 Virtual Thread builder unavailable on Android ART"),
            Map.entry("java/lang/ProcessHandle", "JDK 9 ProcessHandle unavailable on Android ART"),
            Map.entry("java/lang/ref/Cleaner", "JDK 9 Cleaner requires Android API 33+ (minSdk 27)"),
            Map.entry("java/util/concurrent/StructuredTaskScope", "JDK 25 StructuredTaskScope unavailable on Android ART"),
            Map.entry("java/util/concurrent/Flow", "JDK 9 Flow requires Android API 30+ (minSdk 27)"),
            Map.entry("java/util/HexFormat", "JDK 17 HexFormat requires Android API 34+ (minSdk 27)"),
            Map.entry("java/util/SequencedCollection", "JDK 21 SequencedCollection requires Android API 35+ (minSdk 27)"),
            Map.entry("java/util/SequencedSet", "JDK 21 SequencedSet requires Android API 35+ (minSdk 27)"),
            Map.entry("java/util/SequencedMap", "JDK 21 SequencedMap requires Android API 35+ (minSdk 27)"),
            Map.entry("java/util/random/", "JDK 17 RandomGenerator requires Android API 35+ (minSdk 27)"),
            Map.entry("java/util/stream/Gatherer", "JDK 24 Stream Gatherers unavailable on Android ART"),
            Map.entry("javax/crypto/KDF", "JDK 25 KDF API unavailable on Android ART"),
            Map.entry("javax/crypto/spec/HKDFParameterSpec", "JDK 25 HKDFParameterSpec unavailable on Android ART")
    );

    private static final Set<String> SEQUENCED_LIST_OWNERS = Set.of(
            "java/util/List",
            "java/util/AbstractList",
            "java/util/ArrayList",
            "java/util/Vector",
            "java/util/Stack",
            "java/util/concurrent/CopyOnWriteArrayList"
    );

    private static final Set<String> SEQUENCED_LIST_METHODS = Set.of(
            "getFirst",
            "getLast",
            "addFirst",
            "addLast",
            "removeFirst",
            "removeLast",
            "reversed"
    );

    private static final Set<String> SEQUENCED_SET_OWNERS = Set.of(
            "java/util/LinkedHashSet",
            "java/util/SortedSet",
            "java/util/NavigableSet",
            "java/util/TreeSet",
            "java/util/concurrent/ConcurrentSkipListSet"
    );

    private static final Set<String> SEQUENCED_SET_METHODS = Set.of(
            "getFirst",
            "getLast",
            "addFirst",
            "addLast",
            "removeFirst",
            "removeLast",
            "reversed"
    );

    private static final Set<String> SEQUENCED_MAP_OWNERS = Set.of(
            "java/util/LinkedHashMap",
            "java/util/SortedMap",
            "java/util/NavigableMap",
            "java/util/TreeMap",
            "java/util/concurrent/ConcurrentSkipListMap"
    );

    private static final Set<String> SEQUENCED_MAP_METHODS = Set.of(
            "firstEntry",
            "lastEntry",
            "pollFirstEntry",
            "pollLastEntry",
            "putFirst",
            "putLast",
            "reversed",
            "sequencedKeySet",
            "sequencedValues",
            "sequencedEntrySet"
    );

    private static final Set<String> DEQUE_REVERSED_OWNERS = Set.of(
            "java/util/Deque",
            "java/util/ArrayDeque",
            "java/util/LinkedList",
            "java/util/concurrent/LinkedBlockingDeque",
            "java/util/concurrent/ConcurrentLinkedDeque"
    );

    private static final Map<RuleKey, String> FORBIDDEN_METHODS_BY_NAME = buildForbiddenMethodsByName();
    private static final Map<ExactRuleKey, String> FORBIDDEN_METHODS_EXACT = buildForbiddenMethodsExact();

    private BilJvmAndroidApiGuard() {
    }

    private static Map<RuleKey, String> buildForbiddenMethodsByName() {
        Map<RuleKey, String> map = new LinkedHashMap<>();
        // java.lang.String (JDK 11-21 -> API 33+/34+/35+)
        for (String name : List.of("isBlank", "strip", "stripLeading", "stripTrailing", "repeat", "lines",
                "indent", "transform", "stripIndent", "translateEscapes", "formatted")) {
            map.put(new RuleKey("java/lang/String", name), "JDK 11+ String." + name + " requires Android API 33+ (minSdk 27)");
        }
        map.put(new RuleKey("java/lang/String", "splitWithDelimiters"), "JDK 21 String.splitWithDelimiters requires Android API 35+ (minSdk 27)");

        // Immutable collection factories (JDK 9-10 -> API 30+)
        for (String owner : List.of("java/util/List", "java/util/Set")) {
            map.put(new RuleKey(owner, "of"), "JDK 9 " + owner + ".of requires Android API 30+ (minSdk 27)");
            map.put(new RuleKey(owner, "copyOf"), "JDK 10 " + owner + ".copyOf requires Android API 30+ (minSdk 27)");
        }
        for (String name : List.of("of", "ofEntries", "entry", "copyOf")) {
            map.put(new RuleKey("java/util/Map", name), "JDK 9/10 Map." + name + " requires Android API 30+ (minSdk 27)");
        }

        // java.io.InputStream / OutputStream / Reader (JDK 9-25 -> API 33+ or unavailable)
        for (String name : List.of("readAllBytes", "readNBytes", "skipNBytes", "transferTo", "nullInputStream")) {
            map.put(new RuleKey("java/io/InputStream", name), "JDK 9-12 InputStream." + name + " requires Android API 33+ (minSdk 27)");
        }
        map.put(new RuleKey("java/io/OutputStream", "nullOutputStream"), "JDK 11 OutputStream.nullOutputStream requires Android API 33+ (minSdk 27)");
        for (String name : List.of("transferTo", "nullReader", "readAllAsString", "readAllLines")) {
            map.put(new RuleKey("java/io/Reader", name), "JDK 11/25 Reader." + name + " unavailable on Android API 27");
        }
        map.put(new RuleKey("java/io/ByteArrayOutputStream", "writeBytes"), "JDK 11 ByteArrayOutputStream.writeBytes requires Android API 33+ (minSdk 27)");

        // java.nio.file.Path / Files (JDK 11-12 -> API 34+)
        map.put(new RuleKey("java/nio/file/Path", "of"), "JDK 11 Path.of requires Android API 34+ (minSdk 27; use Paths.get)");
        for (String name : List.of("readString", "writeString", "mismatch")) {
            map.put(new RuleKey("java/nio/file/Files", name), "JDK 11/12 Files." + name + " requires Android API 34+ (minSdk 27)");
        }

        // java.util.Optional (JDK 9-11 -> API 33+)
        for (String name : List.of("isEmpty", "ifPresentOrElse", "or", "stream")) {
            map.put(new RuleKey("java/util/Optional", name), "JDK 9-11 Optional." + name + " requires Android API 33+ (minSdk 27)");
        }

        // java.util.stream.Stream (JDK 9-24 -> API 34+ or unavailable)
        for (String name : List.of("toList", "mapMulti", "mapMultiToInt", "mapMultiToLong", "mapMultiToDouble",
                "takeWhile", "dropWhile", "ofNullable", "gather")) {
            map.put(new RuleKey("java/util/stream/Stream", name), "JDK 9-24 Stream." + name + " unavailable on Android API 27");
        }

        // java.util.Objects (JDK 9 -> API 30+)
        for (String name : List.of("requireNonNullElse", "requireNonNullElseGet", "checkIndex", "checkFromToIndex", "checkFromIndexSize")) {
            map.put(new RuleKey("java/util/Objects", name), "JDK 9 Objects." + name + " requires Android API 30+ (minSdk 27)");
        }

        // Virtual Threads & Thread API (JDK 19-21 -> unavailable on Android ART)
        for (String name : List.of("newVirtualThreadPerTaskExecutor", "newThreadPerTaskExecutor")) {
            map.put(new RuleKey("java/util/concurrent/Executors", name), "JDK 21 Executors." + name + " unavailable on Android ART");
        }
        for (String name : List.of("ofVirtual", "ofPlatform", "startVirtualThread", "isVirtual", "threadId")) {
            map.put(new RuleKey("java/lang/Thread", name), "JDK 19-21 Thread." + name + " unavailable on Android ART");
        }

        // java.lang.Math / StrictMath (JDK 9-21 -> API 33+/35+)
        for (String owner : List.of("java/lang/Math", "java/lang/StrictMath")) {
            for (String name : List.of("clamp", "multiplyFull", "multiplyHigh", "unsignedMultiplyHigh",
                    "fma", "divideExact", "ceilDiv", "ceilMod", "floorDivExact", "ceilDivExact")) {
                map.put(new RuleKey(owner, name), "JDK 9-21 " + owner + "." + name + " requires Android API 33+ (minSdk 27)");
            }
        }

        // java.util.Arrays (JDK 9 -> API 33+)
        for (String name : List.of("mismatch", "compare", "compareUnsigned")) {
            map.put(new RuleKey("java/util/Arrays", name), "JDK 9 Arrays." + name + " requires Android API 33+ (minSdk 27)");
        }

        // java.util.regex.Matcher (JDK 9 -> API 34+)
        map.put(new RuleKey("java/util/regex/Matcher", "results"), "JDK 9 Matcher.results requires Android API 34+ (minSdk 27)");

        return Map.copyOf(map);
    }

    private static Map<ExactRuleKey, String> buildForbiddenMethodsExact() {
        Map<ExactRuleKey, String> map = new LinkedHashMap<>();
        // Optional.orElseThrow() zero-arg is JDK 10 (API 33+); orElseThrow(Supplier) is Java 8 (API 24+).
        map.put(
                new ExactRuleKey("java/util/Optional", "orElseThrow", "()Ljava/lang/Object;"),
                "JDK 10 Optional.orElseThrow() requires Android API 33+ (minSdk 27)"
        );
        // ByteArrayOutputStream.toString(Charset) is JDK 10 (API 33+); toString(String) is API 1+.
        map.put(
                new ExactRuleKey("java/io/ByteArrayOutputStream", "toString", "(Ljava/nio/charset/Charset;)Ljava/lang/String;"),
                "JDK 10 ByteArrayOutputStream.toString(Charset) requires Android API 33+ (minSdk 27)"
        );
        // URLEncoder/URLDecoder Charset overloads are JDK 10 (API 33+); String charset name overloads are API 1+.
        map.put(
                new ExactRuleKey("java/net/URLEncoder", "encode", "(Ljava/lang/String;Ljava/nio/charset/Charset;)Ljava/lang/String;"),
                "JDK 10 URLEncoder.encode(String, Charset) requires Android API 33+ (minSdk 27)"
        );
        map.put(
                new ExactRuleKey("java/net/URLDecoder", "decode", "(Ljava/lang/String;Ljava/nio/charset/Charset;)Ljava/lang/String;"),
                "JDK 10 URLDecoder.decode(String, Charset) requires Android API 33+ (minSdk 27)"
        );
        // Matcher StringBuilder overloads are JDK 9 (API 34+); StringBuffer overloads are API 1+.
        map.put(
                new ExactRuleKey("java/util/regex/Matcher", "appendReplacement", "(Ljava/lang/StringBuilder;Ljava/lang/String;)Ljava/util/regex/Matcher;"),
                "JDK 9 Matcher.appendReplacement(StringBuilder, String) requires Android API 34+ (minSdk 27)"
        );
        map.put(
                new ExactRuleKey("java/util/regex/Matcher", "appendTail", "(Ljava/lang/StringBuilder;)Ljava/lang/StringBuilder;"),
                "JDK 9 Matcher.appendTail(StringBuilder) requires Android API 34+ (minSdk 27)"
        );
        return Map.copyOf(map);
    }

    public static List<Violation> inspectClassBytes(byte[] classBytes, String sourceLabel) {
        Objects.requireNonNull(classBytes, "classBytes");
        Objects.requireNonNull(sourceLabel, "sourceLabel");
        ClassModel classModel = ClassFile.of().parse(classBytes);
        String ownerClass = classModel.thisClass().asInternalName();
        Map<String, Violation> findings = new LinkedHashMap<>();

        for (MethodModel method : classModel.methods()) {
            String location = method.methodName().stringValue() + method.methodType().stringValue();
            method.code().ifPresent(code -> {
                for (CodeElement element : code) {
                    switch (element) {
                        case InvokeInstruction inv -> checkMemberReference(
                                findings,
                                sourceLabel,
                                ownerClass,
                                location,
                                inv.owner().asInternalName(),
                                inv.name().stringValue(),
                                inv.type().stringValue()
                        );
                        case FieldInstruction fld -> checkClassReference(
                                findings,
                                sourceLabel,
                                ownerClass,
                                location,
                                fld.owner().asInternalName()
                        );
                        case NewObjectInstruction neu -> checkClassReference(
                                findings,
                                sourceLabel,
                                ownerClass,
                                location,
                                neu.className().asInternalName()
                        );
                        case TypeCheckInstruction chk -> checkClassReference(
                                findings,
                                sourceLabel,
                                ownerClass,
                                location,
                                chk.type().asInternalName()
                        );
                        case InvokeDynamicInstruction indy -> {
                            for (ConstantDesc arg : indy.bootstrapArgs()) {
                                if (arg instanceof DirectMethodHandleDesc dmh) {
                                    String internalOwner = descriptorToInternalName(dmh.owner().descriptorString());
                                    if (internalOwner != null) {
                                        checkMemberReference(
                                                findings,
                                                sourceLabel,
                                                ownerClass,
                                                location,
                                                internalOwner,
                                                dmh.methodName(),
                                                dmh.lookupDescriptor()
                                        );
                                    }
                                }
                            }
                        }
                        default -> {
                        }
                    }
                }
            });
        }

        // Sweep constant pool too so field/method signatures, annotations, and bootstrap MethodHandles
        // referencing forbidden JDK 9-25 types or methods cannot slip past CodeModel inspection.
        ConstantPool pool = classModel.constantPool();
        for (PoolEntry entry : pool) {
            switch (entry) {
                case ClassEntry classEntry -> checkClassReference(
                        findings,
                        sourceLabel,
                        ownerClass,
                        "<constant-pool>",
                        classEntry.asInternalName()
                );
                case MethodHandleEntry mh -> {
                    MemberRefEntry ref = mh.reference();
                    checkMemberReference(
                            findings,
                            sourceLabel,
                            ownerClass,
                            "<bootstrap-handle>",
                            ref.owner().asInternalName(),
                            ref.nameAndType().name().stringValue(),
                            ref.nameAndType().type().stringValue()
                    );
                }
                default -> {
                }
            }
        }

        return List.copyOf(findings.values());
    }

    public static int verifyJarOrDirectory(File path, String moduleLabel) {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(moduleLabel, "moduleLabel");
        List<Violation> violations = new ArrayList<>();
        int scannedClasses = scanPath(path, moduleLabel, violations);
        if (scannedClasses <= 0) {
            throw new IllegalStateException(moduleLabel + " produced zero .class files for Android minSdk 27 API guard: " + path);
        }
        if (!violations.isEmpty()) {
            throw buildViolationException(moduleLabel, violations);
        }
        return scannedClasses;
    }

    public static int verifyFiles(Iterable<File> paths, String label) {
        Objects.requireNonNull(paths, "paths");
        Objects.requireNonNull(label, "label");
        List<Violation> violations = new ArrayList<>();
        int scannedClasses = 0;
        for (File path : paths) {
            if (path == null || !path.exists()) {
                throw new IllegalStateException(label + " missing input path: " + path);
            }
            scannedClasses += scanPath(path, path.getName(), violations);
        }
        if (scannedClasses <= 0) {
            throw new IllegalStateException(label + " produced zero .class files for Android minSdk 27 API guard");
        }
        if (!violations.isEmpty()) {
            throw buildViolationException(label, violations);
        }
        return scannedClasses;
    }

    private static int scanPath(File path, String moduleLabel, List<Violation> outViolations) {
        if (path.isDirectory()) {
            int count = 0;
            try (Stream<Path> walk = Files.walk(path.toPath())) {
                List<Path> classFiles = walk
                        .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".class"))
                        .sorted()
                        .toList();
                for (Path classFile : classFiles) {
                    String rel = path.toPath().relativize(classFile).toString().replace('\\', '/');
                    if (rel.equals("module-info.class") || rel.endsWith("/module-info.class")) {
                        continue;
                    }
                    byte[] bytes = Files.readAllBytes(classFile);
                    outViolations.addAll(inspectClassBytes(bytes, moduleLabel + ":" + rel));
                    count++;
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Failed scanning class directory " + path, e);
            }
            return count;
        }
        if (path.isFile() && (path.getName().endsWith(".jar") || path.getName().endsWith(".zip"))) {
            int count = 0;
            try (ZipFile zip = new ZipFile(path)) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (entry.isDirectory() || !name.endsWith(".class")) {
                        continue;
                    }
                    if (name.equals("module-info.class") || name.endsWith("/module-info.class")
                            || name.startsWith("META-INF/versions/")) {
                        continue;
                    }
                    byte[] bytes;
                    try (var in = zip.getInputStream(entry)) {
                        bytes = in.readAllBytes();
                    }
                    outViolations.addAll(inspectClassBytes(bytes, moduleLabel + "!" + name));
                    count++;
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Failed scanning JAR " + path, e);
            }
            return count;
        }
        throw new IllegalStateException(moduleLabel + " unsupported class input (expected directory or .jar): " + path);
    }

    private static void checkClassReference(
            Map<String, Violation> findings,
            String source,
            String ownerClass,
            String location,
            String rawInternalName
    ) {
        String normalized = normalizeInternalClassName(rawInternalName);
        if (normalized == null) {
            return;
        }
        String reason = matchForbiddenClass(normalized);
        if (reason != null) {
            recordFinding(findings, source, ownerClass, location, normalized, reason);
        }
    }

    private static void checkMemberReference(
            Map<String, Violation> findings,
            String source,
            String ownerClass,
            String location,
            String rawOwner,
            String methodName,
            String descriptor
    ) {
        String owner = normalizeInternalClassName(rawOwner);
        if (owner == null) {
            return;
        }
        String classReason = matchForbiddenClass(owner);
        if (classReason != null) {
            recordFinding(findings, source, ownerClass, location, owner + "#" + methodName + descriptor, classReason);
            return;
        }
        String memberReason = matchForbiddenMember(owner, methodName, descriptor);
        if (memberReason != null) {
            recordFinding(findings, source, ownerClass, location, owner + "#" + methodName + descriptor, memberReason);
        }
    }

    private static String matchForbiddenClass(String internalName) {
        for (Map.Entry<String, String> rule : FORBIDDEN_CLASS_PREFIXES) {
            String prefix = rule.getKey();
            if (prefix.endsWith("/")) {
                if (internalName.startsWith(prefix)) {
                    return rule.getValue();
                }
            } else if (internalName.equals(prefix) || internalName.startsWith(prefix + "$")) {
                return rule.getValue();
            }
        }
        return null;
    }

    private static String matchForbiddenMember(String owner, String name, String descriptor) {
        String exact = FORBIDDEN_METHODS_EXACT.get(new ExactRuleKey(owner, name, descriptor));
        if (exact != null) {
            return exact;
        }
        String byName = FORBIDDEN_METHODS_BY_NAME.get(new RuleKey(owner, name));
        if (byName != null) {
            return byName;
        }
        if (SEQUENCED_LIST_OWNERS.contains(owner) && SEQUENCED_LIST_METHODS.contains(name)) {
            return "JDK 21 SequencedCollection method " + owner + "#" + name
                    + " requires Android API 35+ (minSdk 27; use Kotlin stdlib or explicit index)";
        }
        if (SEQUENCED_SET_OWNERS.contains(owner) && SEQUENCED_SET_METHODS.contains(name)) {
            return "JDK 21 SequencedSet method " + owner + "#" + name
                    + " requires Android API 35+ (minSdk 27)";
        }
        if (SEQUENCED_MAP_OWNERS.contains(owner) && SEQUENCED_MAP_METHODS.contains(name)) {
            return "JDK 21 SequencedMap method " + owner + "#" + name
                    + " requires Android API 35+ (minSdk 27)";
        }
        if (DEQUE_REVERSED_OWNERS.contains(owner) && "reversed".equals(name)) {
            return "JDK 21 SequencedCollection method " + owner + "#reversed requires Android API 35+ (minSdk 27)";
        }
        return null;
    }

    private static void recordFinding(
            Map<String, Violation> findings,
            String source,
            String ownerClass,
            String location,
            String target,
            String reason
    ) {
        String key = ownerClass + "|" + target;
        Violation candidate = new Violation(source, ownerClass, location, target, reason);
        Violation existing = findings.get(key);
        if (existing == null || existing.location().startsWith("<")) {
            findings.put(key, candidate);
        }
    }

    private static String normalizeInternalClassName(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String current = raw;
        while (current.startsWith("[")) {
            current = current.substring(1);
        }
        if (current.startsWith("L") && current.endsWith(";")) {
            return current.substring(1, current.length() - 1);
        }
        if (current.length() == 1) {
            return null; // primitive array component
        }
        return current;
    }

    private static String descriptorToInternalName(String descriptor) {
        if (descriptor == null || descriptor.isEmpty()) {
            return null;
        }
        return normalizeInternalClassName(descriptor);
    }

    private static IllegalStateException buildViolationException(String label, List<Violation> violations) {
        StringBuilder sb = new StringBuilder();
        sb.append(label)
                .append(" referenced ")
                .append(violations.size())
                .append(" JDK API(s) unavailable on Android minSdk 27 (coreLibraryDesugaring disabled):");
        for (Violation v : violations) {
            sb.append("\n  - ").append(v.format());
        }
        return new IllegalStateException(sb.toString());
    }
}
