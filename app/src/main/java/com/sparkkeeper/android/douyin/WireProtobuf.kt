package com.sparkkeeper.android.douyin

import java.io.ByteArrayOutputStream

/**
 * Small, bounded protobuf wire codec for Douyin's web IM protocol.
 * Ported directly from backend/douyin/protobuf.py.
 */
object WireProtobuf {
    const val MAX_BYTES: Int = 8 * 1024 * 1024
    private const val MAX_FIELDS: Int = 100_000

    data class Field(
        val number: Int,
        val wire: Int,
        val longValue: Long = 0L,
        val bytesValue: ByteArray = ByteArray(0),
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Field) return false
            return number == other.number &&
                wire == other.wire &&
                longValue == other.longValue &&
                bytesValue.contentEquals(other.bytesValue)
        }

        override fun hashCode(): Int {
            var result = number
            result = 31 * result + wire
            result = 31 * result + longValue.hashCode()
            result = 31 * result + bytesValue.contentHashCode()
            return result
        }
    }

    fun writeVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value.toULong()
        while (v > 127uL) {
            out.write(((v and 127uL) or 128uL).toInt())
            v = v shr 7
        }
        out.write(v.toInt())
    }

    fun varint(value: Long): ByteArray {
        val out = ByteArrayOutputStream(10)
        writeVarint(out, value)
        return out.toByteArray()
    }

    private fun readVarint(data: ByteArray, startOffset: Int): Pair<Long, Int> {
        var offset = startOffset
        var value = 0uL
        var shift = 0
        while (shift < 70) {
            if (offset >= data.size) {
                throw IllegalArgumentException("Truncated protobuf varint")
            }
            val b = data[offset].toInt() and 0xFF
            offset++
            value = value or ((b and 0x7F).toULong() shl shift)
            if ((b and 0x80) == 0) {
                return value.toLong() to offset
            }
            shift += 7
        }
        throw IllegalArgumentException("Oversized protobuf varint")
    }

    fun decode(data: ByteArray): List<Field> {
        if (data.size > MAX_BYTES) {
            throw IllegalArgumentException("Protobuf message too large")
        }
        val fields = ArrayList<Field>()
        var pos = 0
        while (pos < data.size) {
            val (tag, afterTag) = readVarint(data, pos)
            pos = afterTag
            val number = (tag ushr 3).toInt()
            val wire = (tag and 7L).toInt()
            if (number <= 0 || number >= (1 shl 29)) {
                throw IllegalArgumentException("Invalid protobuf field number: $number")
            }
            when (wire) {
                0 -> {
                    val (v, nextPos) = readVarint(data, pos)
                    pos = nextPos
                    fields.add(Field(number = number, wire = 0, longValue = v))
                }
                1, 2, 5 -> {
                    val length = when (wire) {
                        2 -> {
                            val (len, nextPos) = readVarint(data, pos)
                            pos = nextPos
                            if (len < 0 || len > Int.MAX_VALUE) {
                                throw IllegalArgumentException("Invalid protobuf length")
                            }
                            len.toInt()
                        }
                        1 -> 8
                        else -> 4
                    }
                    if (length > data.size - pos) {
                        throw IllegalArgumentException("Truncated protobuf field")
                    }
                    val slice = data.copyOfRange(pos, pos + length)
                    pos += length
                    fields.add(Field(number = number, wire = wire, bytesValue = slice))
                }
                else -> throw IllegalArgumentException("Unsupported protobuf wire type: $wire")
            }
            if (fields.size > MAX_FIELDS) {
                throw IllegalArgumentException("Too many protobuf fields")
            }
        }
        return fields
    }

    fun encode(fields: List<Field>): ByteArray {
        val out = ByteArrayOutputStream()
        for (f in fields) {
            writeVarint(out, (f.number.toLong() shl 3) or f.wire.toLong())
            if (f.wire == 0) {
                writeVarint(out, f.longValue)
            } else {
                if (f.wire == 2) {
                    writeVarint(out, f.bytesValue.size.toLong())
                }
                out.write(f.bytesValue)
            }
        }
        return out.toByteArray()
    }

    fun integer(number: Int, value: Long): Field = Field(number = number, wire = 0, longValue = value)
    fun integer(number: Int, value: Int): Field = Field(number = number, wire = 0, longValue = value.toLong())
    fun blob(number: Int, value: ByteArray): Field = Field(number = number, wire = 2, bytesValue = value)
    fun blob(number: Int, value: String): Field = Field(number = number, wire = 2, bytesValue = value.toByteArray(Charsets.UTF_8))
    fun blob(number: Int, value: List<Field>): Field = Field(number = number, wire = 2, bytesValue = encode(value))

    fun firstField(fields: List<Field>, number: Int): Field? = fields.firstOrNull { it.number == number }

    fun firstLong(fields: List<Field>, number: Int, default: Long? = null): Long? {
        val f = firstField(fields, number) ?: return default
        return if (f.wire == 0) f.longValue else default
    }

    fun firstBytes(fields: List<Field>, number: Int): ByteArray? {
        val f = firstField(fields, number) ?: return null
        return if (f.wire == 2) f.bytesValue else null
    }

    fun text(fields: List<Field>, number: Int, default: String = ""): String {
        val raw = firstBytes(fields, number) ?: return default
        return raw.toString(Charsets.UTF_8)
    }

    fun nested(fields: List<Field>, number: Int): List<Field> {
        val raw = firstBytes(fields, number) ?: return emptyList()
        return decode(raw)
    }

    fun mapEntries(fields: List<Field>, number: Int): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (f in fields) {
            if (f.number == number && f.wire == 2) {
                val entry = decode(f.bytesValue)
                result[text(entry, 1)] = text(entry, 2)
            }
        }
        return result
    }
}
