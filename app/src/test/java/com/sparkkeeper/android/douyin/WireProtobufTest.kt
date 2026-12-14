package com.sparkkeeper.android.douyin

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WireProtobufTest {
    @Test
    fun roundTripPrimitiveAndNestedFields() {
        val inner = listOf(
            WireProtobuf.blob(1, "s:client_message_id"),
            WireProtobuf.blob(2, "msg-12345"),
        )
        val outer = listOf(
            WireProtobuf.integer(1, 100),
            WireProtobuf.integer(2, 987654321L),
            WireProtobuf.blob(4, "续个火花，记得开心～"),
            WireProtobuf.blob(15, inner),
        )
        val encoded = WireProtobuf.encode(outer)
        val decoded = WireProtobuf.decode(encoded)

        assertEquals(100L, WireProtobuf.firstLong(decoded, 1))
        assertEquals(987654321L, WireProtobuf.firstLong(decoded, 2))
        assertEquals("续个火花，记得开心～", WireProtobuf.text(decoded, 4))
        val map = WireProtobuf.mapEntries(decoded, 15)
        assertEquals("msg-12345", map["s:client_message_id"])
    }

    @Test
    fun rejectsTruncatedPayload() {
        val bad = byteArrayOf(0x0A, 0x10, 0x01, 0x02) // declares 16 bytes, only 2 present
        assertThrows(IllegalArgumentException::class.java) {
            WireProtobuf.decode(bad)
        }
    }

    @Test
    fun encodesLargeVarintCorrectly() {
        val value = 123456789012345L
        val encoded = WireProtobuf.encode(listOf(WireProtobuf.integer(7, value)))
        val decoded = WireProtobuf.decode(encoded)
        assertEquals(value, WireProtobuf.firstLong(decoded, 7))
        assertArrayEquals(encoded, WireProtobuf.encode(decoded))
    }
}
