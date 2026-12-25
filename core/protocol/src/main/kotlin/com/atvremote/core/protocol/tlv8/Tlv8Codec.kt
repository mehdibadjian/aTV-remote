package com.atvremote.core.protocol.tlv8

import java.io.ByteArrayOutputStream

enum class TlvTag(val code: Int) {
    Method(0x00),
    Identifier(0x01),
    Salt(0x02),
    PublicKey(0x03),
    Proof(0x04),
    EncryptedData(0x05),
    State(0x06),
    Error(0x07),
    RetryDelay(0x08),
    Certificate(0x09),
    Signature(0x0A),
    Permissions(0x0B),
    FragmentData(0x0C),
    FragmentLast(0x0D),
    Name(0x11),
    Flags(0x13),
    ;

    companion object {
        fun fromCode(code: Int): TlvTag? = entries.find { it.code == code }
    }
}

enum class HapErrorCode(val code: Int) {
    Unknown(0x01),
    Authentication(0x02),
    BackOff(0x03),
    MaxPeers(0x04),
    MaxTries(0x05),
    Unavailable(0x06),
    Busy(0x07),
    ;

    companion object {
        fun fromCode(code: Int): HapErrorCode? = entries.find { it.code == code }
    }
}

object Tlv8Codec {
    private const val MAX_CHUNK_SIZE = 255

    fun encode(items: List<Pair<Int, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((tag, value) in items) {
            require(tag in 0..0xFF) { "TLV8 tag out of range: $tag" }
            if (value.isEmpty()) {
                out.write(tag)
                out.write(0)
            } else {
                var offset = 0
                while (offset < value.size) {
                    val chunkSize = minOf(MAX_CHUNK_SIZE, value.size - offset)
                    out.write(tag)
                    out.write(chunkSize)
                    out.write(value, offset, chunkSize)
                    offset += chunkSize
                }
            }
        }
        return out.toByteArray()
    }

    fun encodeTags(vararg items: Pair<TlvTag, ByteArray>): ByteArray =
        encode(items.map { (tag, value) -> tag.code to value })

    fun decode(data: ByteArray): Map<Int, ByteArray> {
        val result = LinkedHashMap<Int, ByteArray>()
        var offset = 0
        while (offset < data.size) {
            if (offset + 2 > data.size) {
                throw IllegalArgumentException("Truncated TLV8 header at offset $offset (total=${data.size})")
            }
            val tag = data[offset].toInt() and 0xFF
            val length = data[offset + 1].toInt() and 0xFF
            offset += 2
            if (offset + length > data.size) {
                throw IllegalArgumentException(
                    "Truncated TLV8 value for tag 0x${tag.toString(16)}: needed $length bytes at offset $offset (total=${data.size})"
                )
            }
            val chunk = data.copyOfRange(offset, offset + length)
            offset += length
            val existing = result[tag]
            result[tag] = if (existing == null) chunk else existing + chunk
        }
        return result
    }
}

operator fun Map<Int, ByteArray>.get(tag: TlvTag): ByteArray? = this[tag.code]
