// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.settings.backup

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2
import java.io.ByteArrayInputStream
import javax.xml.parsers.ParserConfigurationException
import javax.xml.parsers.SAXParserFactory

internal data class BiliRoamingPreference(
    val type: String,
    val value: String?,
    val strings: List<String> = emptyList()
) {
    fun boolean(): Boolean? = value?.takeIf { type == "boolean" }?.toBooleanStrictOrNull()

    fun integer(): Int? = value?.takeIf { type == "int" }?.toIntOrNull()

    fun string(): String? = value?.takeIf { type == "string" }
}

internal object BiliRoamingBackup {
    data class Decoded(val source: ImportSource.BiliRoaming, val records: List<BackupSetting>)

    fun isXml(bytes: ByteArray): Boolean {
        val hasBom = bytes.size >= 3 && bytes[0] == 0xef.toByte() &&
            bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte()
        for (index in (if (hasBom) 3 else 0) until bytes.size) {
            when (bytes[index].toInt()) {
                9, 10, 13, 32 -> continue
                else -> return bytes[index] == '<'.code.toByte()
            }
        }
        return false
    }

    /** 漫游导出原始 SharedPreferences XML，格式没有应用标识。只读取已核实的漫游键。 */
    fun decode(bytes: ByteArray, catalog: List<SettingSpec>): Decoded {
        if (bytes.size !in 1..SettingsBackupCodec.MAX_FILE_BYTES) {
            throw SettingsBackupFormatException(BackupFormatError.TOO_LARGE, "Backup exceeds the size limit")
        }
        val handler = PreferenceHandler(BiliRoamingSettingMappings.sourceKeys)
        try {
            val reader = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser().xmlReader
            reader.setFeature("http://xml.org/sax/features/external-general-entities", false)
            reader.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler)
            reader.contentHandler = handler
            reader.entityResolver = handler
            reader.errorHandler = handler
            reader.parse(InputSource(ByteArrayInputStream(bytes)).apply { encoding = "UTF-8" })
        } catch (error: SAXException) {
            throw SettingsBackupFormatException(BackupFormatError.INVALID_STRUCTURE, "Invalid preferences XML", error)
        } catch (error: ParserConfigurationException) {
            throw SettingsBackupFormatException(BackupFormatError.UNSUPPORTED_FORMAT, "XML parser unavailable", error)
        }

        if (handler.preferences.keys.none(BiliRoamingSettingMappings.mappedKeys::contains)) {
            throw SettingsBackupFormatException(BackupFormatError.NO_BILI_ROAMING_SETTINGS, "No recognized BiliRoaming settings")
        }
        val specs = catalog.associateBy(SettingSpec::id)
        var matchedKeys = 0
        val records = BiliRoamingSettingMappings.convert(handler.preferences).flatMap { values ->
            values.mapNotNull { (id, value) ->
                val spec = specs[id] ?: return@mapNotNull null
                if (spec.restorePolicy != RestorePolicy.AUTOMATIC || !spec.accepts(value)) return@mapNotNull null
                BackupSetting(id, spec.valueVersion, explicit = true, value = value)
            }.also { if (it.isNotEmpty()) matchedKeys++ }
        }
        return Decoded(ImportSource.BiliRoaming(matchedKeys, handler.count - matchedKeys), records)
    }

    private class PreferenceHandler(private val sourceKeys: Set<String>) : DefaultHandler2() {
        private val names = hashSetOf<String>()
        val count: Int get() = names.size
        val preferences = mutableMapOf<String, BiliRoamingPreference>()

        private var depth = 0
        private var name = ""
        private var type = ""
        private var value: String? = null
        private var text: StringBuilder? = null
        private var strings: MutableList<String>? = null
        private val attributeTypes = setOf("boolean", "int", "long", "float")

        override fun startDTD(name: String?, publicId: String?, systemId: String?) {
            throw SAXException("DTD is not allowed in a settings backup")
        }

        override fun resolveEntity(name: String?, publicId: String?, baseURI: String?, systemId: String?): InputSource {
            return resolveEntity(publicId, systemId)
        }

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource {
            throw SAXException("External entities are not allowed in a settings backup")
        }

        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
            checkXml(uri.isEmpty())
            when (depth) {
                0 -> checkXml(localName == "map" && attributes.length == 0)
                1 -> {
                    type = localName
                    val hasValue = type in attributeTypes
                    checkXml(hasValue || type == "string" || type == "set" || type == "null")
                    name = attributes.getValue("", "name").orEmpty()
                    checkXml(name.isNotEmpty() && names.add(name) && count <= SettingsBackupCodec.MAX_SETTINGS)
                    value = attributes.getValue("", "value")
                    checkXml(if (hasValue) value != null && attributes.length == 2 else attributes.length == 1)
                    if (name in sourceKeys) {
                        if (type == "string") text = StringBuilder()
                        if (type == "set") strings = mutableListOf()
                    }
                }
                2 -> {
                    checkXml(type == "set" && localName == "string" && attributes.length == 0)
                    if (strings != null) text = StringBuilder()
                }
                else -> checkXml(false)
            }
            depth++
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            val stringElement = (depth == 2 && type == "string") || (depth == 3 && type == "set")
            if (stringElement) {
                text?.append(ch, start, length)
            } else {
                for (index in start until start + length) checkXml(ch[index].isWhitespace())
            }
        }

        override fun endElement(uri: String, localName: String, qName: String) {
            when (depth) {
                3 -> strings?.add(requireNotNull(text).toString())
                2 -> {
                    if (name in sourceKeys) {
                        preferences[name] = BiliRoamingPreference(type, text?.toString() ?: value, strings.orEmpty())
                    }
                    value = null
                    strings = null
                }
            }
            text = null
            depth--
        }

        private fun checkXml(valid: Boolean) {
            if (!valid) throw SAXException("Unexpected preferences XML structure")
        }
    }
}
