package com.atvremote.core.airplay

import com.atvremote.core.protocol.companion.RtiKeyboardCodec
import com.atvremote.core.protocol.companion.RtiKeyboardCodec.PlistValue
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToLong

object AirPlayPlistCodec {
    private val BPLIST_MAGIC = "bplist00".toByteArray(Charsets.US_ASCII)
    private const val CM_TIME_VALID = 1L
    private const val CM_TIME_DISALLOWED_FLAGS = 4L or 8L or 16L
    private const val MAX_CM_TIME_SECONDS = 30.0 * 24.0 * 3600.0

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

    fun encodeBplistDict(map: Map<String, Any?>): ByteArray =
        RtiKeyboardCodec.encodeBplist(toPlistDict(map))

    fun encodeCommandEnvelope(command: Map<String, Any?>): ByteArray {
        val inner = encodeBplistDict(command)
        return encodeBplistDict(
            mapOf("params" to mapOf("data" to inner)),
        )
    }

    fun cmTime(seconds: Double): Map<String, Any> {
        val safeSeconds = if (seconds.isFinite()) seconds.coerceAtLeast(0.0) else 0.0
        return linkedMapOf(
            "value" to (safeSeconds * 1000.0).roundToLong(),
            "timescale" to 1000L,
            "flags" to CM_TIME_VALID,
            "epoch" to 0L,
        )
    }

    fun invalidCmTime(): Map<String, Any> = linkedMapOf(
        "value" to 0L,
        "timescale" to 0L,
        "flags" to 0L,
        "epoch" to 0L,
    )

    fun parseCmTimeSeconds(raw: Any?): Double? {
        val map = raw as? Map<*, *> ?: return null
        val flags = map["flags"].asLongOrNull() ?: return null
        if ((flags and CM_TIME_VALID) == 0L || (flags and CM_TIME_DISALLOWED_FLAGS) != 0L) {
            return null
        }
        val value = map["value"].asDoubleOrNull() ?: return null
        val timescale = map["timescale"].asDoubleOrNull() ?: return null
        if (timescale <= 0.0) return null
        val seconds = value / timescale
        if (!seconds.isFinite() || seconds < 0.0 || seconds > MAX_CM_TIME_SECONDS) {
            return null
        }
        return seconds
    }

    fun decodeEventPayload(bytes: ByteArray): Map<String, Any?>? {
        if (bytes.isEmpty()) return null
        val outer = decodePlistDict(bytes)
        val nestedData = (outer["params"] as? Map<*, *>)?.get("data") as? ByteArray
        return if (nestedData != null && nestedData.isNotEmpty()) {
            decodePlistDict(nestedData)
        } else {
            outer
        }
    }

    fun applyPlayQueueEvent(event: Map<String, Any?>, current: AirPlayPlaybackInfo): AirPlayPlaybackInfo {
        val kind = event["kind"] as? String
        if (kind == "response") {
            val info = event["info"] as? Map<*, *> ?: return current
            return mergePlaybackInfoDict(info, current)
        }

        val type = event["type"] as? String
        val name = (event["name"] as? String)?.lowercase(Locale.US)
        return when (type) {
            "playbackState" -> {
                val params = event["params"] as? Map<*, *>
                val merged = if (params != null) mergePlaybackInfoDict(params, current) else current
                val explicitRate = params?.get("rate").asDoubleOrNull()
                when (name) {
                    "playing" -> merged.copy(
                        rate = explicitRate ?: if (merged.rate > 0.01) merged.rate else 1.0,
                        readyToPlay = true,
                        playbackBufferEmpty = false,
                        finished = false,
                    )
                    "paused" -> merged.copy(
                        rate = 0.0,
                        readyToPlay = true,
                        finished = merged.finished,
                    )
                    "ended" -> merged.copy(
                        rate = 0.0,
                        readyToPlay = false,
                        finished = true,
                    )
                    "stopped" -> merged.copy(
                        rate = 0.0,
                        readyToPlay = false,
                        finished = merged.finished,
                    )
                    "readytoplay" -> merged.copy(readyToPlay = true)
                    "loading" -> merged.copy(playbackBufferEmpty = true)
                    else -> merged
                }
            }
            "notification" -> {
                var next = current
                parseCmTimeSeconds(event["position"])?.let { pos ->
                    next = next.copy(positionSeconds = pos)
                }
                when (name) {
                    "itemplayedtoend" -> {
                        next = next.copy(rate = 0.0, readyToPlay = false, finished = true)
                    }
                    "itemremoved" -> {
                        next = next.copy(rate = 0.0, readyToPlay = false)
                    }
                    "playbacklikelytokeepup" -> {
                        event["value"].asBooleanOrNull()?.let { likely ->
                            next = next.copy(
                                playbackLikelyToKeepUp = likely,
                                playbackBufferEmpty = !likely,
                            )
                        }
                    }
                }
                next
            }
            else -> current
        }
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

    private fun mergePlaybackInfoDict(info: Map<*, *>, base: AirPlayPlaybackInfo): AirPlayPlaybackInfo {
        var next = base
        val rawDuration = info["duration"]
        val parsedDuration = parseCmTimeSeconds(rawDuration)
        if (parsedDuration != null) {
            next = next.copy(durationSeconds = parsedDuration)
        } else if (isCmTimeUnbounded(rawDuration)) {
            next = next.copy(durationSeconds = 0.0)
        } else {
            rawDuration.asDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.let {
                next = next.copy(durationSeconds = it)
            }
        }

        val rawPosition = info["position"]
        val parsedPosition = parseCmTimeSeconds(rawPosition)
        if (parsedPosition != null) {
            next = next.copy(positionSeconds = parsedPosition)
        } else {
            rawPosition.asDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.let {
                next = next.copy(positionSeconds = it)
            }
        }

        val explicitRate = info["rate"].asDoubleOrNull()?.takeIf { it.isFinite() }
        if (explicitRate != null) {
            next = next.copy(rate = explicitRate)
        }

        val stateName = (info["playbackState"] as? String)?.lowercase(Locale.US)
        when (stateName) {
            "playing" -> next = next.copy(
                rate = explicitRate ?: if (next.rate > 0.01) next.rate else 1.0,
                readyToPlay = true,
            )
            "paused" -> next = next.copy(
                rate = 0.0,
                readyToPlay = true,
            )
            "stopped", "ended" -> next = next.copy(
                rate = 0.0,
                readyToPlay = false,
            )
            "readytoplay" -> next = next.copy(readyToPlay = true)
        }

        info["playbackLikelyToKeepUp"].asBooleanOrNull()?.let { likely ->
            next = next.copy(
                playbackLikelyToKeepUp = likely,
                playbackBufferEmpty = !likely,
            )
        }
        info["playbackBufferEmpty"].asBooleanOrNull()?.let { empty ->
            next = next.copy(playbackBufferEmpty = empty)
        }
        info["readyToPlay"].asBooleanOrNull()?.let { ready ->
            next = next.copy(readyToPlay = ready)
        }
        return next
    }

    private fun isCmTimeUnbounded(raw: Any?): Boolean {
        val map = raw as? Map<*, *> ?: return false
        val flags = map["flags"].asLongOrNull() ?: return false
        return (flags and (4L or 16L)) != 0L
    }

    private fun toPlistDict(map: Map<*, *>): PlistValue.Dict {
        val entries = LinkedHashMap<String, PlistValue>(map.size)
        for ((k, v) in map) {
            val key = k as? String
                ?: throw AirPlayException.ProtocolError("Plist dictionary key must be String, got ${k?.let { it::class.simpleName }}")
            entries[key] = toPlistValue(v)
        }
        return PlistValue.Dict(entries)
    }

    private fun toPlistValue(value: Any?): PlistValue = when (value) {
        null -> PlistValue.Null
        is PlistValue -> value
        is Boolean -> PlistValue.Bool(value)
        is Byte -> PlistValue.IntVal(value.toLong())
        is Short -> PlistValue.IntVal(value.toLong())
        is Int -> PlistValue.IntVal(value.toLong())
        is Long -> PlistValue.IntVal(value)
        is Float -> PlistValue.Real(value.toDouble())
        is Double -> PlistValue.Real(value)
        is ByteArray -> PlistValue.Data(value)
        is String -> PlistValue.Str(value)
        is List<*> -> PlistValue.Arr(value.map(::toPlistValue))
        is Map<*, *> -> toPlistDict(value)
        else -> throw AirPlayException.ProtocolError("Unsupported plist value type: ${value::class.simpleName}")
    }

    private fun Any?.asLongOrNull(): Long? = when (this) {
        is Long -> this
        is Int -> this.toLong()
        is Short -> this.toLong()
        is Byte -> this.toLong()
        is Number -> this.toLong()
        is String -> this.toLongOrNull()
        else -> null
    }

    private fun Any?.asDoubleOrNull(): Double? = when (this) {
        is Double -> this
        is Float -> this.toDouble()
        is Number -> this.toDouble()
        is String -> this.toDoubleOrNull()
        else -> null
    }

    private fun Any?.asBooleanOrNull(): Boolean? = when (this) {
        is Boolean -> this
        is Number -> this.toLong() != 0L
        is String -> when {
            this.equals("true", ignoreCase = true) || this == "1" -> true
            this.equals("false", ignoreCase = true) || this == "0" -> false
            else -> null
        }
        else -> null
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
