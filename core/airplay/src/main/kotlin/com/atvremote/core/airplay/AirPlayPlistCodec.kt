package com.atvremote.core.airplay

import com.atvremote.core.protocol.companion.RtiKeyboardCodec
import com.atvremote.core.protocol.companion.RtiKeyboardCodec.PlistValue
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

object AirPlayPlistCodec {
    private val BPLIST_MAGIC = "bplist00".toByteArray(Charsets.US_ASCII)

    fun encodePlayBplist(contentLocation: String, startPosition: Double): ByteArray {
        val dict = LinkedHashMap<String, PlistValue>(2).apply {
            put("Content-Location", PlistValue.Str(contentLocation))
            put("Start-Position", PlistValue.Real(startPosition))
        }
        return RtiKeyboardCodec.encodeBplist(PlistValue.Dict(dict))
    }

    fun encodePlayTextParameters(contentLocation: String, startPosition: Double): ByteArray {
        val text = buildString {
            append("Content-Location: ").append(contentLocation).append('\n')
            append("Start-Position: ").append(String.format(Locale.US, "%.6f", startPosition)).append('\n')
        }
        return text.toByteArray(Charsets.UTF_8)
    }

    fun decodePlistDict(bytes: ByteArray): Map<String, Any?> {
        if (bytes.isEmpty()) {
            throw AirPlayException.ProtocolError("Empty plist payload")
        }
        if (isBplist(bytes)) {
            val decoded = try {
                RtiKeyboardCodec.decodeBplist(bytes)
            } catch (e: Exception) {
                throw AirPlayException.ProtocolError("Invalid binary plist: ${e.message}", e)
            }
            val dict = decoded as? PlistValue.Dict
                ?: throw AirPlayException.ProtocolError("Expected bplist dictionary root, got ${decoded::class.simpleName}")
            return convertPlistDict(dict)
        }

        val text = bytes.toString(Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (text.startsWith("<?xml", ignoreCase = true) || text.startsWith("<plist", ignoreCase = true)) {
            return decodeXmlPlistDict(bytes)
        }
        throw AirPlayException.ProtocolError("Unsupported plist format")
    }

    fun parsePlaybackInfo(bytes: ByteArray): AirPlayPlaybackInfo {
        if (bytes.isEmpty()) return AirPlayPlaybackInfo()
        val dict = tryDecodeDictOrNull(bytes)
        if (dict != null) {
            val duration = dict.doubleValue("duration") ?: 0.0
            val position = dict.doubleValue("position") ?: 0.0
            val rate = dict.doubleValue("rate") ?: 0.0
            val readyToPlay = dict.booleanValue("readyToPlay") ?: false
            val bufferEmpty = dict.booleanValue("playbackBufferEmpty") ?: false
            val likelyToKeepUp = dict.booleanValue("playbackLikelyToKeepUp") ?: true
            return AirPlayPlaybackInfo(
                durationSeconds = duration,
                positionSeconds = position,
                rate = rate,
                readyToPlay = readyToPlay,
                playbackBufferEmpty = bufferEmpty,
                playbackLikelyToKeepUp = likelyToKeepUp,
            )
        }

        val params = parseTextParameters(bytes.toString(Charsets.UTF_8))
        val lowerParams = params.entries.associate { (k, v) -> k.lowercase(Locale.US) to v }
        val duration = lowerParams["duration"]?.toDoubleOrNull() ?: 0.0
        val position = lowerParams["position"]?.toDoubleOrNull() ?: 0.0
        val rate = lowerParams["rate"]?.toDoubleOrNull() ?: 0.0
        return AirPlayPlaybackInfo(
            durationSeconds = duration,
            positionSeconds = position,
            rate = rate,
            readyToPlay = duration > 0.0 || position > 0.0,
        )
    }

    fun parseServerInfo(bytes: ByteArray): AirPlayServerInfo {
        if (bytes.isEmpty()) return AirPlayServerInfo()
        val dict = decodePlistDict(bytes)
        val deviceId = dict.stringValue("deviceid")
            ?: dict.stringValue("deviceID")
            ?: dict.stringValue("macAddress")
        val model = dict.stringValue("model")
        val name = dict.stringValue("name")
        val sourceVersion = dict.stringValue("sourceVersion")
            ?: dict.stringValue("srcvers")
        val protocolVersion = dict.stringValue("protocolVersion")
            ?: dict.stringValue("protovers")
            ?: dict.stringValue("pi")
        val features = parseFeatures(dict["features"])
        val statusFlags = parseFeatures(dict["statusFlags"] ?: dict["flags"])

        return AirPlayServerInfo(
            deviceId = deviceId,
            model = model,
            name = name,
            sourceVersion = sourceVersion,
            protocolVersion = protocolVersion,
            features = features,
            statusFlags = statusFlags,
        )
    }

    fun parseTextParameters(text: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val colonIdx = line.indexOf(':')
            if (colonIdx <= 0) continue
            val key = line.substring(0, colonIdx).trim()
            val value = line.substring(colonIdx + 1).trim()
            result[key] = value
        }
        return result
    }

    private fun tryDecodeDictOrNull(bytes: ByteArray): Map<String, Any?>? {
        if (isBplist(bytes)) {
            return decodePlistDict(bytes)
        }
        val trimmed = bytes.toString(Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (trimmed.startsWith("<?xml", ignoreCase = true) || trimmed.startsWith("<plist", ignoreCase = true)) {
            return decodeXmlPlistDict(bytes)
        }
        return null
    }

    private fun isBplist(bytes: ByteArray): Boolean {
        if (bytes.size < BPLIST_MAGIC.size) return false
        for (i in BPLIST_MAGIC.indices) {
            if (bytes[i] != BPLIST_MAGIC[i]) return false
        }
        return true
    }

    private fun convertPlistValue(value: PlistValue): Any? = when (value) {
        PlistValue.Null -> null
        is PlistValue.Bool -> value.value
        is PlistValue.IntVal -> value.value
        is PlistValue.Real -> value.value
        is PlistValue.DateVal -> value.secondsSinceAppleEpoch
        is PlistValue.Data -> value.value
        is PlistValue.Str -> value.value
        is PlistValue.Uid -> value.value
        is PlistValue.Arr -> value.items.map(::convertPlistValue)
        is PlistValue.Dict -> convertPlistDict(value)
    }

    private fun convertPlistDict(dict: PlistValue.Dict): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>(dict.entries.size)
        for ((k, v) in dict.entries) {
            out[k] = convertPlistValue(v)
        }
        return out
    }

    private fun decodeXmlPlistDict(bytes: ByteArray): Map<String, Any?> {
        val document = try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                isValidating = false
                isXIncludeAware = false
                isExpandEntityReferences = false
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", false)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            }
            factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
        } catch (e: Exception) {
            throw AirPlayException.ProtocolError("Failed to parse XML plist: ${e.message}", e)
        }

        val root = document.documentElement
            ?: throw AirPlayException.ProtocolError("Missing XML plist root element")
        val dictElement = if (root.tagName == "dict") {
            root
        } else {
            childElements(root).firstOrNull()
                ?: throw AirPlayException.ProtocolError("Empty XML plist document")
        }

        val parsed = parseXmlElement(dictElement)
        @Suppress("UNCHECKED_CAST")
        return parsed as? Map<String, Any?>
            ?: throw AirPlayException.ProtocolError("Expected <dict> at XML plist root, got <${dictElement.tagName}>")
    }

    private fun parseXmlElement(element: Element): Any? = when (element.tagName) {
        "dict" -> {
            val map = LinkedHashMap<String, Any?>()
            val children = childElements(element)
            var i = 0
            while (i < children.size) {
                val keyNode = children[i]
                if (keyNode.tagName != "key") {
                    throw AirPlayException.ProtocolError("Expected <key> in XML plist <dict>, found <${keyNode.tagName}>")
                }
                if (i + 1 >= children.size) {
                    throw AirPlayException.ProtocolError("Missing value for key '${keyNode.textContent}' in XML plist <dict>")
                }
                val key = keyNode.textContent
                val valueNode = children[i + 1]
                map[key] = parseXmlElement(valueNode)
                i += 2
            }
            map
        }
        "array" -> childElements(element).map(::parseXmlElement)
        "string", "date" -> element.textContent
        "integer" -> element.textContent.trim().toLongOrNull()
            ?: throw AirPlayException.ProtocolError("Invalid XML plist <integer>: '${element.textContent}'")
        "real" -> element.textContent.trim().toDoubleOrNull()
            ?: throw AirPlayException.ProtocolError("Invalid XML plist <real>: '${element.textContent}'")
        "true" -> true
        "false" -> false
        "data" -> {
            val cleaned = element.textContent.trim()
            if (cleaned.isEmpty()) ByteArray(0) else Base64.getMimeDecoder().decode(cleaned)
        }
        else -> throw AirPlayException.ProtocolError("Unsupported XML plist element <${element.tagName}>")
    }

    private fun childElements(parent: Node): List<Element> {
        val result = ArrayList<Element>()
        var child = parent.firstChild
        while (child != null) {
            if (child is Element) {
                result.add(child)
            }
            child = child.nextSibling
        }
        return result
    }

    private fun Map<String, Any?>.stringValue(key: String): String? = this[key] as? String

    private fun Map<String, Any?>.doubleValue(key: String): Double? = when (val v = this[key]) {
        is Double -> v
        is Float -> v.toDouble()
        is Number -> v.toDouble()
        is String -> v.toDoubleOrNull()
        else -> null
    }

    private fun Map<String, Any?>.booleanValue(key: String): Boolean? = when (val v = this[key]) {
        is Boolean -> v
        is Number -> v.toLong() != 0L
        is String -> v.equals("true", ignoreCase = true) || v == "1"
        else -> null
    }

    private fun parseFeatures(raw: Any?): Long = when (raw) {
        is Number -> raw.toLong()
        is String -> {
            val trimmed = raw.trim()
            if (trimmed.contains(',')) {
                val parts = trimmed.split(',')
                val low = parseHexOrDec(parts[0]) ?: 0L
                val high = parseHexOrDec(parts.getOrNull(1).orEmpty()) ?: 0L
                (high shl 32) or (low and 0xFFFFFFFFL)
            } else {
                parseHexOrDec(trimmed) ?: 0L
            }
        }
        else -> 0L
    }

    private fun parseHexOrDec(text: String): Long? {
        val s = text.trim()
        if (s.isEmpty()) return null
        return if (s.startsWith("0x", ignoreCase = true)) {
            s.substring(2).toULongOrNull(16)?.toLong()
        } else {
            s.toLongOrNull()
        }
    }
}
