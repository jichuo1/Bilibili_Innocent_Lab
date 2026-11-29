package com.bilibili.innocentlab.buildlogic;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-Java DEX {@code class_defs} inspector (Configuration Cache safe).
 *
 * <p>Plugin compilation against {@code compileOnly :plugin-api} legitimately records API
 * descriptors in {@code string_ids}/{@code type_ids} as external type references. Bundle-leak
 * checks must inspect {@code class_defs} to detect classes actually defined in the DEX.
 */
public final class BilDexClassDefCheck {
    private static final int DEX_HEADER_MIN_BYTES = 112;
    private static final long DEX_ENDIAN_CONSTANT = 0x1234_5678L;
    private static final int STRING_ID_ITEM_BYTES = 4;
    private static final int TYPE_ID_ITEM_BYTES = 4;
    private static final int CLASS_DEF_ITEM_BYTES = 32;

    private BilDexClassDefCheck() {
    }

    public static Set<String> readDefinedClassDescriptors(byte[] dexBytes, String entryName) {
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
        long classDefsSize = u32(buf, 96);
        long classDefsOff = u32(buf, 100);

        verifyTableBounds(entryName, "string_ids", stringIdsSize, stringIdsOff, STRING_ID_ITEM_BYTES, totalLen);
        verifyTableBounds(entryName, "type_ids", typeIdsSize, typeIdsOff, TYPE_ID_ITEM_BYTES, totalLen);
        verifyTableBounds(entryName, "class_defs", classDefsSize, classDefsOff, CLASS_DEF_ITEM_BYTES, totalLen);

        Set<String> defined = new LinkedHashSet<>();
        for (long i = 0; i < classDefsSize; i++) {
            int defPos = (int) (classDefsOff + i * CLASS_DEF_ITEM_BYTES);
            long classIdx = u32(buf, defPos);
            if (classIdx >= typeIdsSize) {
                throw new IllegalStateException(entryName + " class_def[" + i + "] class_idx out of bounds: " + classIdx);
            }
            int typePos = (int) (typeIdsOff + classIdx * TYPE_ID_ITEM_BYTES);
            long descriptorIdx = u32(buf, typePos);
            if (descriptorIdx >= stringIdsSize) {
                throw new IllegalStateException(entryName + " type_id[" + classIdx + "] descriptor_idx out of bounds: " + descriptorIdx);
            }
            int strIdPos = (int) (stringIdsOff + descriptorIdx * STRING_ID_ITEM_BYTES);
            long stringDataOff = u32(buf, strIdPos);
            String descriptor = readStringData(dexBytes, stringDataOff, entryName, descriptorIdx);
            defined.add(descriptor);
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
