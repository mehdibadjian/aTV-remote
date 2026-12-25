package com.atvremote.core.protocol.opack

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

sealed interface OpackValue

data object OpackNull : OpackValue

data class OpackBool(val value: Boolean) : OpackValue

data class OpackInt(val value: Long, val sizeHint: Int? = null) : OpackValue

data class OpackFloat32(val value: Float) : OpackValue

data class OpackFloat64(val value: Double) : OpackValue

data class OpackString(val value: String) : OpackValue

data class OpackBytes(val value: ByteArray) : OpackValue {
    override fun equals(other: Any?): Boolean =
        this === other || (other is OpackBytes && value.contentEquals(other.value))

    override fun hashCode(): Int = value.contentHashCode()

    override fun toString(): String = "OpackBytes(size=${value.size})"
}

data class OpackUuid(val value: UUID) : OpackValue

data class OpackArray(val items: List<OpackValue>) : OpackValue

data class OpackDict(val entries: LinkedHashMap<OpackValue, OpackValue>) : OpackValue {
    operator fun get(key: String): OpackValue? = entries[OpackString(key)]
    operator fun get(key: OpackValue): OpackValue? = entries[key]
}

fun opackDict(vararg pairs: Pair<String, OpackValue>): OpackDict {
    val map = LinkedHashMap<OpackValue, OpackValue>(pairs.size)
    for ((k, v) in pairs) {
        map[OpackString(k)] = v
    }
    return OpackDict(map)
}

fun opackDictEntries(vararg pairs: Pair<OpackValue, OpackValue>): OpackDict {
    val map = LinkedHashMap<OpackValue, OpackValue>(pairs.size)
    for ((k, v) in pairs) {
        map[k] = v
    }
    return OpackDict(map)
}

fun opackArray(vararg items: OpackValue): OpackArray = OpackArray(items.toList())

fun OpackDict.getString(key: String): String? = (this[key] as? OpackString)?.value

fun OpackDict.getInt(key: String): Long? = (this[key] as? OpackInt)?.value

fun OpackDict.getBytes(key: String): ByteArray? = (this[key] as? OpackBytes)?.value

fun OpackDict.getDict(key: String): OpackDict? = this[key] as? OpackDict

fun OpackDict.getArray(key: String): OpackArray? = this[key] as? OpackArray

fun OpackDict.getBool(key: String): Boolean? = (this[key] as? OpackBool)?.value

fun OpackDict.getFloat(key: String): Double? = when (val v = this[key]) {
    is OpackFloat64 -> v.value
    is OpackFloat32 -> v.value.toDouble()
    is OpackInt -> v.value.toDouble()
    else -> null
}

fun OpackDict.getUuid(key: String): UUID? = (this[key] as? OpackUuid)?.value

class OpackException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

object OpackCodec {
    private const val TAG_TRUE = 0x01
    private const val TAG_FALSE = 0x02
    private const val TAG_ENDLESS_TERMINATOR = 0x03
    private const val TAG_NULL = 0x04
    private const val TAG_UUID = 0x05
    private const val TAG_ABSOLUTE_TIME = 0x06
    private const val TAG_MINUS_ONE = 0x07
    private const val TAG_SMALL_INT_BASE = 0x08
    private const val TAG_SMALL_INT_MAX = 0x2F
    private const val TAG_INT_BASE = 0x30
    private const val TAG_INT_MAX = 0x33
    private const val TAG_FLOAT32 = 0x35
    private const val TAG_FLOAT64 = 0x36
    private const val TAG_STRING_BASE = 0x40
    private const val TAG_STRING_INLINE_MAX = 0x60
    private const val TAG_STRING_LEN_BASE = 0x61
    private const val TAG_STRING_LEN_MAX = 0x64
    private const val TAG_STRING_NULL_TERMINATED = 0x6F
    private const val TAG_BYTES_BASE = 0x70
    private const val TAG_BYTES_INLINE_MAX = 0x90
    private const val TAG_BYTES_LEN_BASE = 0x91
    private const val TAG_BYTES_LEN_MAX = 0x94
    private const val TAG_PTR_BASE = 0xA0
    private const val TAG_PTR_INLINE_MAX = 0xC0
    private const val TAG_PTR_LEN_BASE = 0xC1
    private const val TAG_PTR_LEN_MAX = 0xC4
    private const val TAG_ARRAY_BASE = 0xD0
    private const val TAG_ARRAY_INLINE_MAX = 0xDE
    private const val TAG_ARRAY_ENDLESS = 0xDF
    private const val TAG_DICT_BASE = 0xE0
    private const val TAG_DICT_INLINE_MAX = 0xEE
    private const val TAG_DICT_ENDLESS = 0xEF

    private const val MAX_INLINE_INT = 39L
    private const val MAX_INLINE_LEN = 32
    private const val MAX_INLINE_PTR = 32
    private const val MAX_INLINE_CONTAINER = 14
    private const val MAX_DEPTH = 128

    fun encode(value: OpackValue): ByteArray {
        val out = ByteArrayOutputStream()
        val objectTable = HashMap<ByteArrayKey, Int>()
        encodeValue(value, out, objectTable, depth = 0)
        return out.toByteArray()
    }

    fun decode(data: ByteArray, requireFullConsumption: Boolean = false): OpackValue {
        val (value, consumed) = decodeWithOffset(data)
        if (requireFullConsumption && consumed != data.size) {
            throw OpackException("Trailing bytes after OPACK value: consumed $consumed of ${data.size}")
        }
        return value
    }

    fun decodeWithOffset(data: ByteArray, startOffset: Int = 0): Pair<OpackValue, Int> {
        val decoder = Decoder(data, startOffset)
        val value = decoder.readValue(depth = 0)
        return value to decoder.offset
    }

    private fun encodeValue(
        value: OpackValue,
        out: ByteArrayOutputStream,
        objectTable: HashMap<ByteArrayKey, Int>,
        depth: Int,
    ) {
        if (depth > MAX_DEPTH) {
            throw OpackException("OPACK maximum nesting depth ($MAX_DEPTH) exceeded")
        }

        when (value) {
            OpackNull -> out.write(TAG_NULL)
            is OpackBool -> out.write(if (value.value) TAG_TRUE else TAG_FALSE)
            is OpackArray -> {
                val size = value.items.size
                if (size <= MAX_INLINE_CONTAINER) {
                    out.write(TAG_ARRAY_BASE + size)
                    for (item in value.items) {
                        encodeValue(item, out, objectTable, depth + 1)
                    }
                } else {
                    out.write(TAG_ARRAY_ENDLESS)
                    for (item in value.items) {
                        encodeValue(item, out, objectTable, depth + 1)
                    }
                    out.write(TAG_ENDLESS_TERMINATOR)
                }
            }
            is OpackDict -> {
                val size = value.entries.size
                if (size <= MAX_INLINE_CONTAINER) {
                    out.write(TAG_DICT_BASE + size)
                    for ((k, v) in value.entries) {
                        encodeValue(k, out, objectTable, depth + 1)
                        encodeValue(v, out, objectTable, depth + 1)
                    }
                } else {
                    out.write(TAG_DICT_ENDLESS)
                    for ((k, v) in value.entries) {
                        encodeValue(k, out, objectTable, depth + 1)
                        encodeValue(v, out, objectTable, depth + 1)
                    }
                    out.write(TAG_ENDLESS_TERMINATOR)
                }
            }
            else -> {
                val encoded = encodePrimitive(value)
                // Only multi-byte non-container values participate in the deduplication table.
                if (encoded.size > 1) {
                    val key = ByteArrayKey(encoded)
                    val existingIdx = objectTable[key]
                    if (existingIdx != null) {
                        writePointer(existingIdx, out)
                        return
                    }
                    objectTable[key] = objectTable.size
                }
                out.write(encoded)
            }
        }
    }

    private fun encodePrimitive(value: OpackValue): ByteArray {
        val out = ByteArrayOutputStream()
        when (value) {
            is OpackInt -> writeInt(value, out)
            is OpackFloat32 -> {
                out.write(TAG_FLOAT32)
                writeLeLong(value.value.toRawBits().toLong() and 0xFFFFFFFFL, 4, out)
            }
            is OpackFloat64 -> {
                out.write(TAG_FLOAT64)
                writeLeLong(value.value.toRawBits(), 8, out)
            }
            is OpackString -> {
                val bytes = value.value.toByteArray(Charsets.UTF_8)
                val len = bytes.size
                when {
                    len <= MAX_INLINE_LEN -> out.write(TAG_STRING_BASE + len)
                    len <= 0xFF -> {
                        out.write(TAG_STRING_LEN_BASE)
                        writeLeLong(len.toLong(), 1, out)
                    }
                    len <= 0xFFFF -> {
                        out.write(TAG_STRING_LEN_BASE + 1)
                        writeLeLong(len.toLong(), 2, out)
                    }
                    len <= 0xFFFFFF -> {
                        out.write(TAG_STRING_LEN_BASE + 2)
                        writeLeLong(len.toLong(), 3, out)
                    }
                    else -> {
                        out.write(TAG_STRING_LEN_BASE + 3)
                        writeLeLong(len.toLong(), 4, out)
                    }
                }
                out.write(bytes)
            }
            is OpackBytes -> {
                val bytes = value.value
                val len = bytes.size
                when {
                    len <= MAX_INLINE_LEN -> out.write(TAG_BYTES_BASE + len)
                    len <= 0xFF -> {
                        out.write(TAG_BYTES_LEN_BASE)
                        writeLeLong(len.toLong(), 1, out)
                    }
                    len <= 0xFFFF -> {
                        out.write(TAG_BYTES_LEN_BASE + 1)
                        writeLeLong(len.toLong(), 2, out)
                    }
                    else -> {
                        out.write(TAG_BYTES_LEN_BASE + 2)
                        writeLeLong(len.toLong(), 4, out)
                    }
                }
                out.write(bytes)
            }
            is OpackUuid -> {
                out.write(TAG_UUID)
                val bb = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
                bb.putLong(value.value.mostSignificantBits)
                bb.putLong(value.value.leastSignificantBits)
                out.write(bb.array())
            }
            else -> throw OpackException("Unexpected non-primitive value: $value")
        }
        return out.toByteArray()
    }

    private fun writeInt(intVal: OpackInt, out: ByteArrayOutputStream) {
        val v = intVal.value
        val hint = intVal.sizeHint
        if (hint != null) {
            val tagOffset = when (hint) {
                1 -> 0
                2 -> 1
                4 -> 2
                8 -> 3
                else -> throw OpackException("Unsupported OpackInt sizeHint: $hint (expected 1, 2, 4, or 8)")
            }
            out.write(TAG_INT_BASE + tagOffset)
            writeLeLong(v, hint, out)
            return
        }

        when {
            v == -1L -> out.write(TAG_MINUS_ONE)
            v in 0L..MAX_INLINE_INT -> out.write(TAG_SMALL_INT_BASE + v.toInt())
            v in 40L..0xFFL -> {
                out.write(TAG_INT_BASE)
                writeLeLong(v, 1, out)
            }
            v in 0x100L..0xFFFFL -> {
                out.write(TAG_INT_BASE + 1)
                writeLeLong(v, 2, out)
            }
            v in 0x10000L..0xFFFFFFFFL -> {
                out.write(TAG_INT_BASE + 2)
                writeLeLong(v, 4, out)
            }
            else -> {
                out.write(TAG_INT_BASE + 3)
                writeLeLong(v, 8, out)
            }
        }
    }

    private fun writePointer(index: Int, out: ByteArrayOutputStream) {
        when {
            index <= MAX_INLINE_PTR -> out.write(TAG_PTR_BASE + index)
            index <= 0xFF -> {
                out.write(TAG_PTR_LEN_BASE)
                writeLeLong(index.toLong(), 1, out)
            }
            index <= 0xFFFF -> {
                out.write(TAG_PTR_LEN_BASE + 1)
                writeLeLong(index.toLong(), 2, out)
            }
            else -> {
                out.write(TAG_PTR_LEN_BASE + 2)
                writeLeLong(index.toLong(), 4, out)
            }
        }
    }

    private fun writeLeLong(value: Long, byteCount: Int, out: ByteArrayOutputStream) {
        for (i in 0 until byteCount) {
            out.write(((value ushr (i * 8)) and 0xFFL).toInt())
        }
    }

    private class Decoder(private val data: ByteArray, startOffset: Int) {
        var offset: Int = startOffset
            private set
        private val objectList = ArrayList<OpackValue>()

        fun readValue(depth: Int): OpackValue {
            if (depth > MAX_DEPTH) {
                throw OpackException("OPACK maximum nesting depth ($MAX_DEPTH) exceeded")
            }
            val b = readUnsignedByte()
            return when (b) {
                TAG_TRUE -> OpackBool(true)
                TAG_FALSE -> OpackBool(false)
                TAG_NULL -> OpackNull
                TAG_MINUS_ONE -> OpackInt(-1L)
                TAG_UUID -> {
                    val bytes = readBytes(16)
                    val bb = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
                    OpackUuid(UUID(bb.long, bb.long)).also { objectList.add(it) }
                }
                TAG_ABSOLUTE_TIME -> {
                    val v = readLeLong(8)
                    OpackInt(v).also { objectList.add(it) }
                }
                in TAG_SMALL_INT_BASE..TAG_SMALL_INT_MAX -> OpackInt((b - TAG_SMALL_INT_BASE).toLong())
                in TAG_INT_BASE..TAG_INT_MAX -> {
                    val size = 1 shl (b and 0x0F)
                    val v = if (size == 8) readLeLong(8) else readUnsignedLeLong(size)
                    OpackInt(v).also { objectList.add(it) }
                }
                TAG_FLOAT32 -> {
                    val bits = readUnsignedLeLong(4).toInt()
                    OpackFloat32(Float.fromBits(bits)).also { objectList.add(it) }
                }
                TAG_FLOAT64 -> {
                    val bits = readLeLong(8)
                    OpackFloat64(Double.fromBits(bits)).also { objectList.add(it) }
                }
                in TAG_STRING_BASE..TAG_STRING_INLINE_MAX -> {
                    val len = b - TAG_STRING_BASE
                    val value = OpackString(String(readBytes(len), Charsets.UTF_8))
                    if (len > 0) objectList.add(value)
                    value
                }
                in TAG_STRING_LEN_BASE..TAG_STRING_LEN_MAX -> {
                    val lenByteCount = b and 0x0F // 1, 2, 3, or 4
                    val len = readLengthChecked(lenByteCount)
                    val value = OpackString(String(readBytes(len), Charsets.UTF_8))
                    if (len > 0) objectList.add(value)
                    value
                }
                TAG_STRING_NULL_TERMINATED -> {
                    val start = offset
                    while (offset < data.size && data[offset].toInt() != 0) {
                        offset++
                    }
                    if (offset >= data.size) {
                        throw OpackException("Unterminated null-terminated OPACK string")
                    }
                    val len = offset - start
                    val value = OpackString(String(data, start, len, Charsets.UTF_8))
                    offset++ // consume null terminator
                    if (len > 0) objectList.add(value)
                    value
                }
                in TAG_BYTES_BASE..TAG_BYTES_INLINE_MAX -> {
                    val len = b - TAG_BYTES_BASE
                    val value = OpackBytes(readBytes(len))
                    if (len > 0) objectList.add(value)
                    value
                }
                in TAG_BYTES_LEN_BASE..TAG_BYTES_LEN_MAX -> {
                    // Asymmetry vs strings: 0x91..0x94 use 1, 2, 4, 8 length bytes.
                    val lenByteCount = 1 shl ((b and 0x0F) - 1)
                    val len = readLengthChecked(lenByteCount)
                    val value = OpackBytes(readBytes(len))
                    if (len > 0) objectList.add(value)
                    value
                }
                in TAG_PTR_BASE..TAG_PTR_INLINE_MAX -> {
                    resolvePointer(b - TAG_PTR_BASE)
                }
                in TAG_PTR_LEN_BASE..TAG_PTR_LEN_MAX -> {
                    val idxByteCount = 1 shl ((b and 0x0F) - 1)
                    val idx = readLengthChecked(idxByteCount)
                    resolvePointer(idx)
                }
                in TAG_ARRAY_BASE..TAG_ARRAY_INLINE_MAX -> {
                    val count = b - TAG_ARRAY_BASE
                    val items = ArrayList<OpackValue>(count)
                    repeat(count) {
                        items.add(readValue(depth + 1))
                    }
                    OpackArray(items)
                }
                TAG_ARRAY_ENDLESS -> {
                    val items = ArrayList<OpackValue>()
                    while (true) {
                        if (peekUnsignedByte() == TAG_ENDLESS_TERMINATOR) {
                            offset++
                            break
                        }
                        items.add(readValue(depth + 1))
                    }
                    OpackArray(items)
                }
                in TAG_DICT_BASE..TAG_DICT_INLINE_MAX -> {
                    val count = b - TAG_DICT_BASE
                    val map = LinkedHashMap<OpackValue, OpackValue>(count)
                    repeat(count) {
                        val k = readValue(depth + 1)
                        val v = readValue(depth + 1)
                        map[k] = v
                    }
                    OpackDict(map)
                }
                TAG_DICT_ENDLESS -> {
                    val map = LinkedHashMap<OpackValue, OpackValue>()
                    while (true) {
                        if (peekUnsignedByte() == TAG_ENDLESS_TERMINATOR) {
                            offset++
                            break
                        }
                        val k = readValue(depth + 1)
                        val v = readValue(depth + 1)
                        map[k] = v
                    }
                    OpackDict(map)
                }
                else -> throw OpackException("Unsupported OPACK opcode: 0x${b.toString(16).padStart(2, '0')} at offset ${offset - 1}")
            }
        }

        private fun resolvePointer(index: Int): OpackValue {
            if (index !in objectList.indices) {
                throw OpackException("OPACK object pointer index $index out of range (size=${objectList.size})")
            }
            return objectList[index]
        }

        private fun peekUnsignedByte(): Int {
            if (offset >= data.size) {
                throw OpackException("Unexpected end of OPACK data at offset $offset")
            }
            return data[offset].toInt() and 0xFF
        }

        private fun readUnsignedByte(): Int {
            val v = peekUnsignedByte()
            offset++
            return v
        }

        private fun readBytes(count: Int): ByteArray {
            if (count < 0 || offset > data.size - count) {
                throw OpackException("Truncated OPACK data: needed $count bytes at offset $offset (total=${data.size})")
            }
            val result = data.copyOfRange(offset, offset + count)
            offset += count
            return result
        }

        private fun readUnsignedLeLong(byteCount: Int): Long {
            if (offset > data.size - byteCount) {
                throw OpackException("Truncated OPACK integer: needed $byteCount bytes at offset $offset (total=${data.size})")
            }
            var result = 0L
            for (i in 0 until byteCount) {
                result = result or ((data[offset + i].toLong() and 0xFFL) shl (i * 8))
            }
            offset += byteCount
            return result
        }

        private fun readLeLong(byteCount: Int): Long = readUnsignedLeLong(byteCount)

        private fun readLengthChecked(byteCount: Int): Int {
            val raw = readUnsignedLeLong(byteCount)
            if (raw < 0L || raw > Int.MAX_VALUE.toLong()) {
                throw OpackException("OPACK length out of supported range: $raw")
            }
            return raw.toInt()
        }
    }

    private class ByteArrayKey(val bytes: ByteArray) {
        private val hash = bytes.contentHashCode()

        override fun equals(other: Any?): Boolean =
            this === other || (other is ByteArrayKey && bytes.contentEquals(other.bytes))

        override fun hashCode(): Int = hash
    }
}
