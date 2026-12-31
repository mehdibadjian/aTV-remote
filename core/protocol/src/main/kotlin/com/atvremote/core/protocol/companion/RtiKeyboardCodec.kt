package com.atvremote.core.protocol.companion

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Minimal Apple binary property list (bplist00) and NSKeyedArchiver codec for
 * Remote Text Input (_tiD / _tiC) keyboard payloads.
 */
object RtiKeyboardCodec {
    private val MAGIC = "bplist00".toByteArray(Charsets.US_ASCII)
    private const val TRAILER_SIZE = 32
    private const val APPLE_EPOCH_OFFSET_SECONDS = 978307200.0

    data class TextInputData(
        val sessionUuid: UUID?,
        val text: String = "",
        val title: String? = null,
        val active: Boolean = true,
    )

    sealed interface PlistValue {
        data object Null : PlistValue
        data class Bool(val value: Boolean) : PlistValue
        data class IntVal(val value: Long) : PlistValue
        data class Real(val value: Double) : PlistValue
        data class DateVal(val secondsSinceAppleEpoch: Double) : PlistValue
        data class Data(val value: ByteArray) : PlistValue {
            override fun equals(other: Any?): Boolean =
                this === other || (other is Data && value.contentEquals(other.value))

            override fun hashCode(): Int = value.contentHashCode()
        }
        data class Str(val value: String) : PlistValue
        data class Uid(val value: Long) : PlistValue
        data class Arr(val items: List<PlistValue>) : PlistValue
        data class Dict(val entries: LinkedHashMap<String, PlistValue>) : PlistValue
    }

    fun parseTextInputData(bplist: ByteArray): TextInputData? {
        if (bplist.isEmpty()) return null
        val root = try {
            decodeBplist(bplist) as? PlistValue.Dict ?: return null
        } catch (_: IllegalArgumentException) {
            return null
        }

        val objects = (root.entries["\$objects"] as? PlistValue.Arr)?.items
        val topDict = root.entries["\$top"] as? PlistValue.Dict
        if (objects != null && topDict != null) {
            val rootRef = topDict.entries["root"] ?: topDict.entries.values.firstOrNull()
            val resolvedRoot = resolve(rootRef, objects, mutableSetOf()) as? Map<*, *> ?: return null

            val sessionUuid = extractUuid(resolvedRoot["sessionUUID"])
                ?: extractUuid(resolvedRoot["targetSessionUUID"])
                ?: extractUuid((resolvedRoot["documentTraits"] as? Map<*, *>)?.get("sessionUUID"))

            val docState = resolvedRoot["documentState"] as? Map<*, *>
            val docSt = docState?.get("docSt") as? Map<*, *>
            val text = (docSt?.get("contextBeforeInput") as? String)
                ?: (docState?.get("contextBeforeInput") as? String)
                ?: (resolvedRoot["contextBeforeInput"] as? String)
                ?: ""

            val docTraits = resolvedRoot["documentTraits"] as? Map<*, *>
            val title = (docTraits?.get("title") as? String)
                ?: (docTraits?.get("prompt") as? String)
                ?: (resolvedRoot["title"] as? String)

            return TextInputData(
                sessionUuid = sessionUuid,
                text = text,
                title = title,
                active = true,
            )
        }

        // Plain (non-NSKeyedArchiver) plist dictionary fallback.
        val sessionUuid = extractUuidFromPlist(root.entries["sessionUUID"])
            ?: extractUuidFromPlist(root.entries["targetSessionUUID"])
        val docState = root.entries["documentState"] as? PlistValue.Dict
        val text = (docState?.entries?.get("contextBeforeInput") as? PlistValue.Str)?.value
            ?: (root.entries["contextBeforeInput"] as? PlistValue.Str)?.value
            ?: ""
        val docTraits = root.entries["documentTraits"] as? PlistValue.Dict
        val title = (docTraits?.entries?.get("title") as? PlistValue.Str)?.value
            ?: (docTraits?.entries?.get("prompt") as? PlistValue.Str)?.value
            ?: (root.entries["title"] as? PlistValue.Str)?.value

        return TextInputData(
            sessionUuid = sessionUuid,
            text = text,
            title = title,
            active = true,
        )
    }

    fun clearTextPayload(sessionUuid: UUID, deleteCount: Int = 1024): ByteArray {
        val objects = mutableListOf<PlistValue>()
        objects.add(PlistValue.Str("\$null")) // 0

        val rootIdx = 1L
        val uuidObjIdx = 2L
        val uuidBytesIdx = 3L
        val uuidClassIdx = 4L
        val keyboardOutIdx = 5L
        val emptyStrIdx = 6L
        val keyboardOutClassIdx = 7L
        val opsClassIdx = 8L

        objects.add(
            plistDict(
                "targetSessionUUID" to PlistValue.Uid(uuidObjIdx),
                "textToAssert" to PlistValue.Uid(emptyStrIdx),
                "keyboardOutput" to PlistValue.Uid(keyboardOutIdx),
                "\$class" to PlistValue.Uid(opsClassIdx),
            )
        )
        objects.add(
            plistDict(
                "NS.uuidbytes" to PlistValue.Uid(uuidBytesIdx),
                "\$class" to PlistValue.Uid(uuidClassIdx),
            )
        )
        objects.add(PlistValue.Data(uuidToBytes(sessionUuid)))
        objects.add(nsClassDescriptor("NSUUID"))
        objects.add(
            plistDict(
                "insertionText" to PlistValue.Uid(emptyStrIdx),
                "backwardDeletionCount" to PlistValue.IntVal(deleteCount.toLong()),
                "\$class" to PlistValue.Uid(keyboardOutClassIdx),
            )
        )
        objects.add(PlistValue.Str(""))
        objects.add(nsClassDescriptor("TIKeyboardOutput"))
        objects.add(nsClassDescriptor("RTITextOperations"))

        return encodeBplist(
            plistDict(
                "\$version" to PlistValue.IntVal(100000L),
                "\$archiver" to PlistValue.Str("NSKeyedArchiver"),
                "\$top" to plistDict("root" to PlistValue.Uid(rootIdx)),
                "\$objects" to PlistValue.Arr(objects),
            )
        )
    }

    fun insertTextPayload(sessionUuid: UUID, text: String): ByteArray {
        val objects = mutableListOf<PlistValue>()
        objects.add(PlistValue.Str("\$null")) // 0

        val rootIdx = 1L
        val uuidObjIdx = 2L
        val uuidBytesIdx = 3L
        val uuidClassIdx = 4L
        val keyboardOutIdx = 5L
        val textIdx = 6L
        val keyboardOutClassIdx = 7L
        val opsClassIdx = 8L

        objects.add(
            plistDict(
                "targetSessionUUID" to PlistValue.Uid(uuidObjIdx),
                "keyboardOutput" to PlistValue.Uid(keyboardOutIdx),
                "\$class" to PlistValue.Uid(opsClassIdx),
            )
        )
        objects.add(
            plistDict(
                "NS.uuidbytes" to PlistValue.Uid(uuidBytesIdx),
                "\$class" to PlistValue.Uid(uuidClassIdx),
            )
        )
        objects.add(PlistValue.Data(uuidToBytes(sessionUuid)))
        objects.add(nsClassDescriptor("NSUUID"))
        objects.add(
            plistDict(
                "insertionText" to PlistValue.Uid(textIdx),
                "\$class" to PlistValue.Uid(keyboardOutClassIdx),
            )
        )
        objects.add(PlistValue.Str(text))
        objects.add(nsClassDescriptor("TIKeyboardOutput"))
        objects.add(nsClassDescriptor("RTITextOperations"))

        return encodeBplist(
            plistDict(
                "\$version" to PlistValue.IntVal(100000L),
                "\$archiver" to PlistValue.Str("NSKeyedArchiver"),
                "\$top" to plistDict("root" to PlistValue.Uid(rootIdx)),
                "\$objects" to PlistValue.Arr(objects),
            )
        )
    }

    fun encodeBplist(root: PlistValue): ByteArray {
        val objects = ArrayList<PlistValue>()
        val objectIndexMap = HashMap<ObjectKey, Int>()
        val arrRefs = java.util.IdentityHashMap<PlistValue.Arr, List<Int>>()
        val dictRefs = java.util.IdentityHashMap<PlistValue.Dict, List<Pair<Int, Int>>>()

        fun collect(value: PlistValue): Int {
            val key = if (value is PlistValue.Arr || value is PlistValue.Dict) null else ObjectKey(value)
            if (key != null) {
                objectIndexMap[key]?.let { return it }
            }
            val idx = objects.size
            objects.add(value)
            if (key != null) {
                objectIndexMap[key] = idx
            }
            when (value) {
                is PlistValue.Arr -> {
                    arrRefs[value] = value.items.map(::collect)
                }
                is PlistValue.Dict -> {
                    val pairs = value.entries.entries.map { (k, v) ->
                        val kRef = collect(PlistValue.Str(k))
                        val vRef = collect(v)
                        kRef to vRef
                    }
                    dictRefs[value] = pairs
                }
                else -> Unit
            }
            return idx
        }

        val topObject = collect(root)
        val numObjects = objects.size
        val refSize = byteSizeForUnsigned(numObjects.toLong())

        val body = ByteArrayOutputStream()
        body.write(MAGIC)
        val offsets = LongArray(numObjects)

        for (i in 0 until numObjects) {
            offsets[i] = body.size().toLong()
            val obj = objects[i]
            when (obj) {
                PlistValue.Null -> body.write(0x00)
                is PlistValue.Bool -> body.write(if (obj.value) 0x09 else 0x08)
                is PlistValue.IntVal -> writeBplistInt(body, obj.value)
                is PlistValue.Real -> {
                    body.write(0x23)
                    writeBeLong(body, obj.value.toRawBits(), 8)
                }
                is PlistValue.DateVal -> {
                    body.write(0x33)
                    writeBeLong(body, obj.secondsSinceAppleEpoch.toRawBits(), 8)
                }
                is PlistValue.Data -> {
                    writeSizedMarker(body, 0x40, obj.value.size)
                    body.write(obj.value)
                }
                is PlistValue.Str -> {
                    val isAscii = obj.value.all { it.code in 0..0x7F }
                    if (isAscii) {
                        val bytes = obj.value.toByteArray(Charsets.US_ASCII)
                        writeSizedMarker(body, 0x50, bytes.size)
                        body.write(bytes)
                    } else {
                        val bytes = obj.value.toByteArray(Charsets.UTF_16BE)
                        writeSizedMarker(body, 0x60, bytes.size / 2)
                        body.write(bytes)
                    }
                }
                is PlistValue.Uid -> {
                    val size = byteSizeForUnsigned(obj.value)
                    body.write(0x80 or (size - 1))
                    writeBeLong(body, obj.value, size)
                }
                is PlistValue.Arr -> {
                    val refs = arrRefs[obj] ?: emptyList()
                    writeSizedMarker(body, 0xA0, refs.size)
                    for (r in refs) {
                        writeBeLong(body, r.toLong(), refSize)
                    }
                }
                is PlistValue.Dict -> {
                    val pairs = dictRefs[obj] ?: emptyList()
                    writeSizedMarker(body, 0xD0, pairs.size)
                    for ((kRef, _) in pairs) {
                        writeBeLong(body, kRef.toLong(), refSize)
                    }
                    for ((_, vRef) in pairs) {
                        writeBeLong(body, vRef.toLong(), refSize)
                    }
                }
            }
        }

        val offsetTableOffset = body.size().toLong()
        val offsetIntSize = byteSizeForUnsigned(offsetTableOffset)
        for (off in offsets) {
            writeBeLong(body, off, offsetIntSize)
        }

        // 32-byte trailer: 6 unused bytes, offsetIntSize, objectRefSize, numObjects, topObject, offsetTableOffset
        repeat(6) { body.write(0) }
        body.write(offsetIntSize)
        body.write(refSize)
        writeBeLong(body, numObjects.toLong(), 8)
        writeBeLong(body, topObject.toLong(), 8)
        writeBeLong(body, offsetTableOffset, 8)
        return body.toByteArray()
    }

    fun decodeBplist(bytes: ByteArray): PlistValue {
        if (bytes.size < MAGIC.size + TRAILER_SIZE) {
            throw IllegalArgumentException("Invalid bplist00: too short (${bytes.size} bytes)")
        }
        for (i in MAGIC.indices) {
            if (bytes[i] != MAGIC[i]) {
                throw IllegalArgumentException("Invalid bplist00 magic header")
            }
        }

        val trailerStart = bytes.size - TRAILER_SIZE
        val offsetIntSize = bytes[trailerStart + 6].toInt() and 0xFF
        val objectRefSize = bytes[trailerStart + 7].toInt() and 0xFF
        val numObjects = readBeUnsignedLong(bytes, trailerStart + 8, 8)
        val topObject = readBeUnsignedLong(bytes, trailerStart + 16, 8)
        val offsetTableOffset = readBeUnsignedLong(bytes, trailerStart + 24, 8)

        require(offsetIntSize in listOf(1, 2, 4, 8)) { "Invalid offsetIntSize: $offsetIntSize" }
        require(objectRefSize in listOf(1, 2, 4, 8)) { "Invalid objectRefSize: $objectRefSize" }
        require(numObjects >= 0 && numObjects <= Int.MAX_VALUE) { "Invalid numObjects: $numObjects" }
        require(topObject in 0 until numObjects) { "Invalid topObject index: $topObject" }
        require(offsetTableOffset >= MAGIC.size && offsetTableOffset <= trailerStart) {
            "Invalid offsetTableOffset: $offsetTableOffset"
        }
        require(offsetTableOffset + numObjects * offsetIntSize <= trailerStart) {
            "bplist00 offset table exceeds trailer boundary"
        }

        val offsets = LongArray(numObjects.toInt()) { i ->
            readBeUnsignedLong(bytes, (offsetTableOffset + i * offsetIntSize).toInt(), offsetIntSize)
        }

        fun readLength(markerLow: Int, pos: Int): Pair<Int, Int> {
            if (markerLow < 0x0F) return markerLow to pos
            val (intVal, nextPos) = readIntObject(bytes, pos)
            require(intVal in 0..Int.MAX_VALUE.toLong()) { "bplist00 length out of range: $intVal" }
            return intVal.toInt() to nextPos
        }

        fun parseObject(index: Int, visiting: MutableSet<Int>): PlistValue {
            require(index in offsets.indices) { "bplist00 object index out of range: $index" }
            require(visiting.add(index)) { "Cyclic reference in bplist00 at object $index" }
            try {
                val objStart = offsets[index].toInt()
                require(objStart in MAGIC.size until trailerStart) { "Invalid object offset: $objStart" }
                val marker = bytes[objStart].toInt() and 0xFF
                val type = marker ushr 4
                val info = marker and 0x0F
                val pos = objStart + 1

                return when (type) {
                    0x0 -> when (info) {
                        0x0, 0xF -> PlistValue.Null
                        0x8 -> PlistValue.Bool(false)
                        0x9 -> PlistValue.Bool(true)
                        else -> throw IllegalArgumentException("Unsupported bplist00 simple marker: 0x${marker.toString(16)}")
                    }
                    0x1 -> PlistValue.IntVal(readIntObject(bytes, objStart).first)
                    0x2 -> {
                        val size = 1 shl info
                        when (size) {
                            4 -> PlistValue.Real(Float.fromBits(readBeUnsignedLong(bytes, pos, 4).toInt()).toDouble())
                            8 -> PlistValue.Real(Double.fromBits(readBeLong(bytes, pos, 8)))
                            else -> throw IllegalArgumentException("Unsupported bplist00 real size: $size")
                        }
                    }
                    0x3 -> {
                        require(info == 3) { "Unsupported bplist00 date info: $info" }
                        val secs = Double.fromBits(readBeLong(bytes, pos, 8))
                        PlistValue.DateVal(secs)
                    }
                    0x4 -> {
                        val (len, start) = readLength(info, pos)
                        requireBounds(bytes, start, len)
                        PlistValue.Data(bytes.copyOfRange(start, start + len))
                    }
                    0x5 -> {
                        val (len, start) = readLength(info, pos)
                        requireBounds(bytes, start, len)
                        PlistValue.Str(String(bytes, start, len, Charsets.US_ASCII))
                    }
                    0x6 -> {
                        val (charCount, start) = readLength(info, pos)
                        val byteLen = charCount * 2
                        requireBounds(bytes, start, byteLen)
                        PlistValue.Str(String(bytes, start, byteLen, Charsets.UTF_16BE))
                    }
                    0x7 -> {
                        val (len, start) = readLength(info, pos)
                        requireBounds(bytes, start, len)
                        PlistValue.Str(String(bytes, start, len, Charsets.UTF_8))
                    }
                    0x8 -> {
                        val uidLen = info + 1
                        requireBounds(bytes, pos, uidLen)
                        PlistValue.Uid(readBeUnsignedLong(bytes, pos, uidLen))
                    }
                    0xA, 0xC -> {
                        val (count, start) = readLength(info, pos)
                        requireBounds(bytes, start, count * objectRefSize)
                        val items = ArrayList<PlistValue>(count)
                        for (i in 0 until count) {
                            val ref = readBeUnsignedLong(bytes, start + i * objectRefSize, objectRefSize).toInt()
                            items.add(parseObject(ref, visiting))
                        }
                        PlistValue.Arr(items)
                    }
                    0xD -> {
                        val (count, start) = readLength(info, pos)
                        requireBounds(bytes, start, count * objectRefSize * 2)
                        val map = LinkedHashMap<String, PlistValue>(count)
                        for (i in 0 until count) {
                            val kRef = readBeUnsignedLong(bytes, start + i * objectRefSize, objectRefSize).toInt()
                            val vRef = readBeUnsignedLong(
                                bytes,
                                start + (count + i) * objectRefSize,
                                objectRefSize,
                            ).toInt()
                            val keyObj = parseObject(kRef, visiting)
                            val keyStr = (keyObj as? PlistValue.Str)?.value
                                ?: throw IllegalArgumentException("bplist00 dict key must be string, got $keyObj")
                            map[keyStr] = parseObject(vRef, visiting)
                        }
                        PlistValue.Dict(map)
                    }
                    else -> throw IllegalArgumentException("Unsupported bplist00 marker: 0x${marker.toString(16)}")
                }
            } finally {
                visiting.remove(index)
            }
        }

        return parseObject(topObject.toInt(), mutableSetOf())
    }

    private fun resolve(value: PlistValue?, objects: List<PlistValue>, visiting: MutableSet<Int>): Any? {
        if (value == null) return null
        return when (value) {
            PlistValue.Null -> null
            is PlistValue.Bool -> value.value
            is PlistValue.IntVal -> value.value
            is PlistValue.Real -> value.value
            is PlistValue.DateVal -> value.secondsSinceAppleEpoch + APPLE_EPOCH_OFFSET_SECONDS
            is PlistValue.Data -> value.value
            is PlistValue.Str -> if (value.value == "\$null") null else value.value
            is PlistValue.Uid -> {
                val idx = value.value.toInt()
                if (idx !in objects.indices || !visiting.add(idx)) return null
                try {
                    resolve(objects[idx], objects, visiting)
                } finally {
                    visiting.remove(idx)
                }
            }
            is PlistValue.Arr -> value.items.map { resolve(it, objects, visiting) }
            is PlistValue.Dict -> {
                val out = LinkedHashMap<String, Any?>(value.entries.size)
                for ((k, v) in value.entries) {
                    out[k] = resolve(v, objects, visiting)
                }
                out
            }
        }
    }

    private fun extractUuid(raw: Any?): UUID? = when (raw) {
        is UUID -> raw
        is String -> try {
            UUID.fromString(raw)
        } catch (_: IllegalArgumentException) {
            null
        }
        is ByteArray -> if (raw.size == 16) bytesToUuid(raw) else null
        is Map<*, *> -> extractUuid(raw["NS.uuidbytes"])
        else -> null
    }

    private fun extractUuidFromPlist(raw: PlistValue?): UUID? = when (raw) {
        is PlistValue.Str -> try {
            UUID.fromString(raw.value)
        } catch (_: IllegalArgumentException) {
            null
        }
        is PlistValue.Data -> if (raw.value.size == 16) bytesToUuid(raw.value) else null
        is PlistValue.Dict -> extractUuidFromPlist(raw.entries["NS.uuidbytes"])
        else -> null
    }

    private fun nsClassDescriptor(className: String): PlistValue.Dict = plistDict(
        "\$classname" to PlistValue.Str(className),
        "\$classes" to PlistValue.Arr(listOf(PlistValue.Str(className), PlistValue.Str("NSObject"))),
    )

    private fun plistDict(vararg pairs: Pair<String, PlistValue>): PlistValue.Dict {
        val map = LinkedHashMap<String, PlistValue>(pairs.size)
        for ((k, v) in pairs) {
            map[k] = v
        }
        return PlistValue.Dict(map)
    }

    private fun uuidToBytes(uuid: UUID): ByteArray {
        val bb = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
        bb.putLong(uuid.mostSignificantBits)
        bb.putLong(uuid.leastSignificantBits)
        return bb.array()
    }

    private fun bytesToUuid(bytes: ByteArray): UUID {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        return UUID(bb.long, bb.long)
    }

    private fun writeSizedMarker(out: ByteArrayOutputStream, baseType: Int, size: Int) {
        if (size < 0x0F) {
            out.write(baseType or size)
        } else {
            out.write(baseType or 0x0F)
            writeBplistInt(out, size.toLong())
        }
    }

    private fun writeBplistInt(out: ByteArrayOutputStream, value: Long) {
        when {
            value < 0L -> {
                out.write(0x13)
                writeBeLong(out, value, 8)
            }
            value in 0L..0xFFL -> {
                out.write(0x10)
                writeBeLong(out, value, 1)
            }
            value in 0L..0xFFFFL -> {
                out.write(0x11)
                writeBeLong(out, value, 2)
            }
            value in 0L..0xFFFFFFFFL -> {
                out.write(0x12)
                writeBeLong(out, value, 4)
            }
            else -> {
                out.write(0x13)
                writeBeLong(out, value, 8)
            }
        }
    }

    private fun readIntObject(bytes: ByteArray, pos: Int): Pair<Long, Int> {
        requireBounds(bytes, pos, 1)
        val marker = bytes[pos].toInt() and 0xFF
        require((marker ushr 4) == 0x1) { "Expected bplist00 integer marker at offset $pos, got 0x${marker.toString(16)}" }
        val size = 1 shl (marker and 0x0F)
        requireBounds(bytes, pos + 1, size)
        val value = when (size) {
            1, 2, 4 -> readBeUnsignedLong(bytes, pos + 1, size)
            8 -> readBeLong(bytes, pos + 1, 8)
            16 -> readBeLong(bytes, pos + 9, 8)
            else -> throw IllegalArgumentException("Unsupported bplist00 int size: $size")
        }
        return value to (pos + 1 + size)
    }

    private fun byteSizeForUnsigned(value: Long): Int = when {
        value <= 0xFFL -> 1
        value <= 0xFFFFL -> 2
        value <= 0xFFFFFFFFL -> 4
        else -> 8
    }

    private fun writeBeLong(out: ByteArrayOutputStream, value: Long, byteCount: Int) {
        for (i in byteCount - 1 downTo 0) {
            out.write(((value ushr (i * 8)) and 0xFFL).toInt())
        }
    }

    private fun readBeUnsignedLong(bytes: ByteArray, offset: Int, byteCount: Int): Long {
        requireBounds(bytes, offset, byteCount)
        var result = 0L
        for (i in 0 until byteCount) {
            result = (result shl 8) or (bytes[offset + i].toLong() and 0xFFL)
        }
        return result
    }

    private fun readBeLong(bytes: ByteArray, offset: Int, byteCount: Int): Long =
        readBeUnsignedLong(bytes, offset, byteCount)

    private fun requireBounds(bytes: ByteArray, offset: Int, length: Int) {
        if (offset < 0 || length < 0 || offset > bytes.size - length) {
            throw IllegalArgumentException(
                "Truncated bplist00 data: offset=$offset, length=$length, total=${bytes.size}"
            )
        }
    }

    private data class ObjectKey(val value: PlistValue)
}
