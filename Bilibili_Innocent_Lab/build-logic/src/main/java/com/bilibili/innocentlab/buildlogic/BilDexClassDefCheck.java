// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilibili.innocentlab.buildlogic;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-Java DEX {@code class_defs} and method ABI inspector (Configuration Cache safe).
 *
 * <p>Plugin compilation against {@code compileOnly :plugin-api} legitimately records API
 * descriptors in {@code string_ids}/{@code type_ids} as external type references. Bundle-leak
 * checks inspect {@code class_defs} to detect classes actually defined in the DEX, and R8 runtime
 * ABI checks inspect defined classes and methods across output DEX shards to guarantee bridged
 * {@code :plugin-api} and {@code kotlin.*} runtime contracts were not stripped or signature-mangled.
 */
public final class BilDexClassDefCheck {
    private static final int DEX_HEADER_MIN_BYTES = 112;
    private static final long DEX_ENDIAN_CONSTANT = 0x1234_5678L;
    private static final long DEX_NO_INDEX = 0xFFFF_FFFFL;
    private static final int STRING_ID_ITEM_BYTES = 4;
    private static final int TYPE_ID_ITEM_BYTES = 4;
    private static final int PROTO_ID_ITEM_BYTES = 12;
    private static final int METHOD_ID_ITEM_BYTES = 8;
    private static final int CLASS_DEF_ITEM_BYTES = 32;

    private static final List<String> REQUIRED_PLUGIN_RUNTIME_CLASSES = List.of(
            "Lcom/bilab/plugin/api/spi/BilPlugin;",
            "Lcom/bilab/plugin/api/spi/PluginHostContext;",
            "Lcom/bilab/plugin/api/spi/PluginSession;",
            "Lcom/bilab/plugin/api/model/PluginManifest;",
            "Lcom/bilab/plugin/api/spi/PluginFrameRifeOpenResult;",
            "Lcom/bilab/plugin/api/spi/PluginSrScenePrediction;",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifier;",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifierOpenResult;",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifierFactory;",
            "Lkotlin/jvm/internal/DefaultConstructorMarker;",
            "Lkotlin/jvm/internal/Intrinsics;",
            "Lkotlin/collections/SetsKt;",
            "Lkotlin/collections/CollectionsKt;",
            "Lkotlin/collections/ArraysKt;",
            "Lkotlin/Result;",
            "Lkotlin/ResultKt;",
            "Lkotlin/Pair;",
            "Lkotlin/TuplesKt;",
            "Lkotlin/Unit;",
            "Lkotlin/io/CloseableKt;",
            "Lkotlin/jvm/functions/Function0;",
            "Lkotlin/jvm/functions/Function1;",
            "Lkotlin/jvm/functions/Function2;",
            "Lkotlin/math/MathKt;",
            "Lkotlin/ranges/IntRange;",
            "Lkotlin/ranges/RangesKt;",
            "Lkotlin/text/Charsets;"
    );

    // These declarations are called directly across the plugin DEX boundary.
    private static final List<String> REQUIRED_PLUGIN_INSTANCE_METHODS = List.of(
            "Lcom/bilab/plugin/api/spi/BilPlugin;->getManifest()Lcom/bilab/plugin/api/model/PluginManifest;",
            "Lcom/bilab/plugin/api/spi/BilPlugin;->onLoad(Lcom/bilab/plugin/api/spi/PluginHostContext;)Lcom/bilab/plugin/api/spi/PluginSession;",
            "Lcom/bilab/plugin/api/spi/BilPlugin;->onUnload(Lcom/bilab/plugin/api/spi/PluginSession;)V",
            "Lcom/bilab/plugin/api/spi/PluginSession;->getPluginId()Ljava/lang/String;",
            "Lcom/bilab/plugin/api/model/PluginManifest;-><init>(Ljava/lang/String;ILjava/lang/String;Ljava/lang/String;Lcom/bilab/plugin/api/model/PluginTier;IIJJLjava/util/Set;Ljava/util/List;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/util/List;Ljava/util/Set;ILkotlin/jvm/internal/DefaultConstructorMarker;)V",
            "Lcom/bilab/plugin/api/spi/PluginFrameRifeOpenResult;-><init>(ILcom/bilab/plugin/api/spi/PluginFrameRifeEngine;ILkotlin/jvm/internal/DefaultConstructorMarker;)V",
            "Lcom/bilab/plugin/api/spi/PluginSrScenePrediction;-><init>(IFFFZI)V",
            "Lcom/bilab/plugin/api/spi/PluginSrScenePrediction;->getStatusCode()I",
            "Lcom/bilab/plugin/api/spi/PluginSrScenePrediction;->getAnimeProb()F",
            "Lcom/bilab/plugin/api/spi/PluginSrScenePrediction;->getLiveProb()F",
            "Lcom/bilab/plugin/api/spi/PluginSrScenePrediction;->getUiProb()F",
            "Lcom/bilab/plugin/api/spi/PluginSrScenePrediction;->isTransition()Z",
            "Lcom/bilab/plugin/api/spi/PluginSrScenePrediction;->getErrorCode()I",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifier;->getInputSize()I",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifier;->getEnterAnimeThreshold()F",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifier;->getExitAnimeThreshold()F",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifier;->isAvailable()Z",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifier;->isNativeLoaded()Z",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifier;->getBackendCode()I",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifier;->classifyRgba([BIIZ)Lcom/bilab/plugin/api/spi/PluginSrScenePrediction;",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifier;->close()V",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifierOpenResult;-><init>(ILcom/bilab/plugin/api/spi/PluginSrSceneClassifier;II)V",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifierOpenResult;->getStatusCode()I",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifierOpenResult;->getClassifier()Lcom/bilab/plugin/api/spi/PluginSrSceneClassifier;",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifierOpenResult;->getBackendCode()I",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifierOpenResult;->getErrorCode()I",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifierFactory;->getFactoryApiVersion()I",
            "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifierFactory;->open(Ljava/io/File;Ljava/io/File;JLjava/lang/String;)Lcom/bilab/plugin/api/spi/PluginSrSceneClassifierOpenResult;"
    );

    // Kotlin facade static functions can be declared by a superclass (e.g. SetsKt__SetsKt).
    private static final List<String> REQUIRED_STATIC_HELPERS = List.of(
            "Lkotlin/collections/SetsKt;->setOf([Ljava/lang/Object;)Ljava/util/Set;",
            "Lkotlin/ResultKt;->createFailure(Ljava/lang/Throwable;)Ljava/lang/Object;",
            "Lkotlin/jvm/internal/Intrinsics;->areEqual(Ljava/lang/Object;Ljava/lang/Object;)Z"
    );

    private BilDexClassDefCheck() {
    }

    private record DexHeaderTables(
            ByteBuffer buf,
            String[] strings,
            String[] types,
            long classDefsSize,
            long classDefsOff,
            long protoIdsSize,
            long protoIdsOff,
            long methodIdsSize,
            long methodIdsOff,
            long totalLen
    ) {
    }

    private static final class UlebReader {
        private final byte[] data;
        private final String entryName;
        int pos;

        UlebReader(byte[] data, int startPos, String entryName) {
            this.data = data;
            this.pos = startPos;
            this.entryName = entryName;
        }

        int readUleb128() {
            int result = 0;
            int shift = 0;
            int count = 0;
            while (pos < data.length) {
                int b = data[pos++] & 0xFF;
                result |= (b & 0x7F) << shift;
                count++;
                if ((b & 0x80) == 0) {
                    return result;
                }
                if (count >= 5) {
                    throw new IllegalStateException(entryName + " has invalid ULEB128 integer");
                }
                shift += 7;
            }
            throw new IllegalStateException(entryName + " truncated while reading ULEB128");
        }
    }

    private static DexHeaderTables parseHeaderTables(byte[] dexBytes, String entryName) {
        Objects.requireNonNull(entryName, "entryName");
        if (dexBytes == null || dexBytes.length < DEX_HEADER_MIN_BYTES) {
            throw new IllegalStateException(entryName + " is too small to be a valid DEX file");
        }
        if (dexBytes[0] != 'd' || dexBytes[1] != 'e' || dexBytes[2] != 'x' || dexBytes[3] != '\n'
                || !isAsciiDigit(dexBytes[4]) || !isAsciiDigit(dexBytes[5]) || !isAsciiDigit(dexBytes[6])
                || dexBytes[7] != 0) {
            throw new IllegalStateException(entryName + " has invalid DEX magic header");
        }

        ByteBuffer buf = ByteBuffer.wrap(dexBytes).order(ByteOrder.LITTLE_ENDIAN);
        long totalLen = dexBytes.length;
        long fileSize = u32(buf, 32);
        long headerSize = u32(buf, 36);
        long endianTag = u32(buf, 40);
        if (endianTag != DEX_ENDIAN_CONSTANT) {
            throw new IllegalStateException(entryName + " has unsupported DEX endian tag: 0x" + Long.toHexString(endianTag));
        }
        if (headerSize < DEX_HEADER_MIN_BYTES || fileSize < headerSize || fileSize > totalLen) {
            throw new IllegalStateException(entryName + " has invalid DEX header/file size bounds");
        }

        long stringIdsSize = u32(buf, 56);
        long stringIdsOff = u32(buf, 60);
        long typeIdsSize = u32(buf, 64);
        long typeIdsOff = u32(buf, 68);
        long protoIdsSize = u32(buf, 72);
        long protoIdsOff = u32(buf, 76);
        long methodIdsSize = u32(buf, 88);
        long methodIdsOff = u32(buf, 92);
        long classDefsSize = u32(buf, 96);
        long classDefsOff = u32(buf, 100);

        verifyTableBounds(entryName, "string_ids", stringIdsSize, stringIdsOff, STRING_ID_ITEM_BYTES, totalLen);
        verifyTableBounds(entryName, "type_ids", typeIdsSize, typeIdsOff, TYPE_ID_ITEM_BYTES, totalLen);
        verifyTableBounds(entryName, "proto_ids", protoIdsSize, protoIdsOff, PROTO_ID_ITEM_BYTES, totalLen);
        verifyTableBounds(entryName, "method_ids", methodIdsSize, methodIdsOff, METHOD_ID_ITEM_BYTES, totalLen);
        verifyTableBounds(entryName, "class_defs", classDefsSize, classDefsOff, CLASS_DEF_ITEM_BYTES, totalLen);

        String[] strings = new String[(int) stringIdsSize];
        for (int i = 0; i < strings.length; i++) {
            long strDataOff = u32(buf, (int) (stringIdsOff + (long) i * STRING_ID_ITEM_BYTES));
            strings[i] = readStringData(dexBytes, strDataOff, entryName, i);
        }

        String[] types = new String[(int) typeIdsSize];
        for (int i = 0; i < types.length; i++) {
            long descriptorIdx = u32(buf, (int) (typeIdsOff + (long) i * TYPE_ID_ITEM_BYTES));
            if (descriptorIdx >= strings.length) {
                throw new IllegalStateException(entryName + " type_id[" + i + "] descriptor_idx out of bounds: " + descriptorIdx);
            }
            types[i] = strings[(int) descriptorIdx];
        }

        return new DexHeaderTables(
                buf,
                strings,
                types,
                classDefsSize,
                classDefsOff,
                protoIdsSize,
                protoIdsOff,
                methodIdsSize,
                methodIdsOff,
                totalLen
        );
    }

    public static Set<String> readDefinedClassDescriptors(byte[] dexBytes, String entryName) {
        DexHeaderTables tables = parseHeaderTables(dexBytes, entryName);
        Set<String> defined = new LinkedHashSet<>();
        for (long i = 0; i < tables.classDefsSize(); i++) {
            int defPos = (int) (tables.classDefsOff() + i * CLASS_DEF_ITEM_BYTES);
            long classIdx = u32(tables.buf(), defPos);
            if (classIdx >= tables.types().length) {
                throw new IllegalStateException(entryName + " class_def[" + i + "] class_idx out of bounds: " + classIdx);
            }
            defined.add(tables.types()[(int) classIdx]);
        }
        return Collections.unmodifiableSet(defined);
    }

    public static void verifyNoDefinedPackagePrefix(
            byte[] dexBytes,
            String entryName,
            String forbiddenDescriptorPrefix
    ) {
        Objects.requireNonNull(forbiddenDescriptorPrefix, "forbiddenDescriptorPrefix");
        Set<String> defined = readDefinedClassDescriptors(dexBytes, entryName);
        if (defined.isEmpty()) {
            throw new IllegalStateException(entryName + " contains zero class_defs");
        }
        List<String> leaked = new ArrayList<>();
        for (String descriptor : defined) {
            if (descriptor.startsWith(forbiddenDescriptorPrefix)) {
                leaked.add(descriptor);
            }
        }
        if (!leaked.isEmpty()) {
            throw new IllegalStateException(entryName + " defined forbidden classes: " + leaked);
        }
    }

    public static void verifyPluginRuntimeAbi(List<byte[]> dexFiles, String label) {
        Objects.requireNonNull(label, "label");
        if (dexFiles == null || dexFiles.isEmpty()) {
            throw new IllegalStateException(label + " produced zero DEX files for plugin runtime ABI check");
        }
        Set<String> allDefinedClasses = new LinkedHashSet<>();
        Map<String, Boolean> publicMethodIsStatic = new HashMap<>();
        Map<String, String> allSuperclasses = new HashMap<>();
        for (int i = 0; i < dexFiles.size(); i++) {
            String shardLabel = label + "[dex#" + (i + 1) + "]";
            byte[] dexBytes = dexFiles.get(i);
            collectDefinedClassesAndMethods(dexBytes, shardLabel, allDefinedClasses, publicMethodIsStatic, allSuperclasses);
        }

        List<String> missingClasses = new ArrayList<>();
        for (String requiredClass : REQUIRED_PLUGIN_RUNTIME_CLASSES) {
            if (!allDefinedClasses.contains(requiredClass)) {
                missingClasses.add(requiredClass);
            }
        }
        List<String> missingMethods = new ArrayList<>();
        for (String requiredMethod : REQUIRED_PLUGIN_INSTANCE_METHODS) {
            if (!Boolean.FALSE.equals(publicMethodIsStatic.get(requiredMethod))) {
                missingMethods.add(requiredMethod);
            }
        }
        for (String requiredMethod : REQUIRED_STATIC_HELPERS) {
            if (!isStaticHelperResolvable(requiredMethod, publicMethodIsStatic, allSuperclasses)) {
                missingMethods.add(requiredMethod);
            }
        }
        if (!missingClasses.isEmpty() || !missingMethods.isEmpty()) {
            throw new IllegalStateException(
                    label + " stripped or renamed required Tier-C plugin runtime ABI entries: missingClasses="
                            + missingClasses + ", missingMethods=" + missingMethods
            );
        }
    }

    private static boolean isStaticHelperResolvable(
            String requiredMethod,
            Map<String, Boolean> publicMethodIsStatic,
            Map<String, String> superclasses
    ) {
        int arrowIdx = requiredMethod.indexOf("->");
        if (arrowIdx <= 0) {
            return false;
        }
        String owner = requiredMethod.substring(0, arrowIdx);
        String memberSuffix = requiredMethod.substring(arrowIdx);
        Set<String> visited = new HashSet<>();
        String current = owner;
        while (current != null && visited.add(current)) {
            Boolean isStatic = publicMethodIsStatic.get(current + memberSuffix);
            if (isStatic != null) return isStatic;
            current = superclasses.get(current);
        }
        return false;
    }

    private static void collectDefinedClassesAndMethods(
            byte[] dexBytes,
            String entryName,
            Set<String> outClasses,
            Map<String, Boolean> publicMethodIsStatic,
            Map<String, String> outSuperclasses
    ) {
        DexHeaderTables tables = parseHeaderTables(dexBytes, entryName);

        String[] protoSignatures = new String[(int) tables.protoIdsSize()];
        for (int i = 0; i < protoSignatures.length; i++) {
            int pos = (int) (tables.protoIdsOff() + (long) i * PROTO_ID_ITEM_BYTES);
            long returnTypeIdx = u32(tables.buf(), pos + 4);
            long paramsOff = u32(tables.buf(), pos + 8);
            if (returnTypeIdx >= tables.types().length) {
                throw new IllegalStateException(entryName + " proto_id[" + i + "] return_type_idx out of bounds: " + returnTypeIdx);
            }
            StringBuilder sb = new StringBuilder("(");
            if (paramsOff != 0L) {
                if (paramsOff < DEX_HEADER_MIN_BYTES || paramsOff + 4 > tables.totalLen()) {
                    throw new IllegalStateException(entryName + " proto_id[" + i + "] parameters_off out of bounds: " + paramsOff);
                }
                long paramCount = u32(tables.buf(), (int) paramsOff);
                long listBytes = 4L + paramCount * 2L;
                if (listBytes > tables.totalLen() || paramsOff > tables.totalLen() - listBytes) {
                    throw new IllegalStateException(entryName + " proto_id[" + i + "] type_list out of bounds: size=" + paramCount);
                }
                for (long j = 0; j < paramCount; j++) {
                    int typeIdx = tables.buf().getShort((int) (paramsOff + 4L + j * 2L)) & 0xFFFF;
                    if (typeIdx >= tables.types().length) {
                        throw new IllegalStateException(entryName + " proto_id[" + i + "] param type_idx out of bounds: " + typeIdx);
                    }
                    sb.append(tables.types()[typeIdx]);
                }
            }
            sb.append(')').append(tables.types()[(int) returnTypeIdx]);
            protoSignatures[i] = sb.toString();
        }

        String[] methodSignatures = new String[(int) tables.methodIdsSize()];
        for (int i = 0; i < methodSignatures.length; i++) {
            int pos = (int) (tables.methodIdsOff() + (long) i * METHOD_ID_ITEM_BYTES);
            int classIdx = tables.buf().getShort(pos) & 0xFFFF;
            int protoIdx = tables.buf().getShort(pos + 2) & 0xFFFF;
            long nameIdx = u32(tables.buf(), pos + 4);
            if (classIdx >= tables.types().length || protoIdx >= protoSignatures.length || nameIdx >= tables.strings().length) {
                throw new IllegalStateException(entryName + " method_id[" + i + "] index out of bounds");
            }
            methodSignatures[i] = tables.types()[classIdx] + "->" + tables.strings()[(int) nameIdx] + protoSignatures[protoIdx];
        }

        for (long i = 0; i < tables.classDefsSize(); i++) {
            int defPos = (int) (tables.classDefsOff() + i * CLASS_DEF_ITEM_BYTES);
            long classIdx = u32(tables.buf(), defPos);
            if (classIdx >= tables.types().length) {
                throw new IllegalStateException(entryName + " class_def[" + i + "] class_idx out of bounds: " + classIdx);
            }
            String classDescriptor = tables.types()[(int) classIdx];
            outClasses.add(classDescriptor);
            long superclassIdx = u32(tables.buf(), defPos + 8);
            if (superclassIdx != DEX_NO_INDEX) {
                if (superclassIdx >= tables.types().length) {
                    throw new IllegalStateException(entryName + " class_def[" + i + "] superclass_idx out of bounds: " + superclassIdx);
                }
                outSuperclasses.put(classDescriptor, tables.types()[(int) superclassIdx]);
            }
            long classDataOff = u32(tables.buf(), defPos + 24);
            if (classDataOff != 0L) {
                if (classDataOff < DEX_HEADER_MIN_BYTES || classDataOff >= tables.totalLen()) {
                    throw new IllegalStateException(entryName + " class_def[" + i + "] class_data_off out of bounds: " + classDataOff);
                }
                UlebReader reader = new UlebReader(dexBytes, (int) classDataOff, entryName);
                int staticFieldsSize = reader.readUleb128();
                int instanceFieldsSize = reader.readUleb128();
                int directMethodsSize = reader.readUleb128();
                int virtualMethodsSize = reader.readUleb128();
                if (staticFieldsSize < 0 || instanceFieldsSize < 0 || directMethodsSize < 0 || virtualMethodsSize < 0) {
                    throw new IllegalStateException(entryName + " class_def[" + i + "] has negative class_data counts");
                }
                for (int f = 0; f < staticFieldsSize + instanceFieldsSize; f++) {
                    reader.readUleb128();
                    reader.readUleb128();
                }
                readMethodList(reader, directMethodsSize, methodSignatures, publicMethodIsStatic, entryName);
                readMethodList(reader, virtualMethodsSize, methodSignatures, publicMethodIsStatic, entryName);
            }
        }
    }

    private static void readMethodList(UlebReader reader, int count, String[] signatures,
                                       Map<String, Boolean> publicMethodIsStatic, String entryName) {
        int methodIdx = 0;
        for (int i = 0; i < count; i++) {
            methodIdx += reader.readUleb128();
            int access = reader.readUleb128();
            reader.readUleb128(); // code_off
            if (methodIdx < 0 || methodIdx >= signatures.length) {
                throw new IllegalStateException(entryName + " class_data method_idx out of bounds: " + methodIdx);
            }
            if (java.lang.reflect.Modifier.isPublic(access)) {
                publicMethodIsStatic.put(signatures[methodIdx], java.lang.reflect.Modifier.isStatic(access));
            }
        }
    }

    private static void verifyTableBounds(
            String entryName,
            String tableName,
            long count,
            long offset,
            int itemBytes,
            long totalLen
    ) {
        if (count == 0L) {
            return;
        }
        long bytesNeeded = count * (long) itemBytes;
        if (offset < DEX_HEADER_MIN_BYTES || bytesNeeded > totalLen || offset > totalLen - bytesNeeded) {
            throw new IllegalStateException(
                    entryName + " " + tableName + " out of bounds (off=" + offset + ", count=" + count + ")"
            );
        }
    }

    private static String readStringData(byte[] dexBytes, long offset, String entryName, long stringIdx) {
        if (offset < DEX_HEADER_MIN_BYTES || offset >= dexBytes.length) {
            throw new IllegalStateException(entryName + " string_data[" + stringIdx + "] offset out of bounds: " + offset);
        }
        int pos = (int) offset;
        int ulebCount = 0;
        while (pos < dexBytes.length) {
            int b = dexBytes[pos++] & 0xFF;
            ulebCount++;
            if ((b & 0x80) == 0) {
                break;
            }
            if (ulebCount >= 5) {
                throw new IllegalStateException(entryName + " string_data[" + stringIdx + "] has invalid ULEB128 length");
            }
        }
        if (pos > dexBytes.length) {
            throw new IllegalStateException(entryName + " string_data[" + stringIdx + "] truncated in length prefix");
        }
        int start = pos;
        while (pos < dexBytes.length && dexBytes[pos] != 0) {
            pos++;
        }
        if (pos >= dexBytes.length) {
            throw new IllegalStateException(entryName + " string_data[" + stringIdx + "] missing NUL terminator");
        }
        return new String(dexBytes, start, pos - start, StandardCharsets.UTF_8);
    }

    private static long u32(ByteBuffer buf, int offset) {
        return buf.getInt(offset) & 0xFFFF_FFFFL;
    }

    private static boolean isAsciiDigit(byte b) {
        return b >= '0' && b <= '9';
    }
}
