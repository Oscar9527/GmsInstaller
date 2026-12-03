package com.gms.installer

import com.gms.installer.data.proto.ProtoWireReader
import com.gms.installer.data.proto.getBytesList
import com.gms.installer.data.proto.getString
import com.gms.installer.data.proto.getVarint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtoWireReaderTest {
    @Test fun parsesVarintAndNestedMessage() {
        val nested = fieldString(1, "你好")
        val bytes = fieldVarint(1, 300) + fieldBytes(2, nested)
        val fields = ProtoWireReader.parseFields(bytes)
        assertEquals(300L, fields.getVarint(1))
        assertEquals("你好", ProtoWireReader.parseFields(fields.getBytesList(2).single()).getString(1))
    }

    @Test fun skipsFixedAndGroupsSafely() {
        val group = tag(3, 3) + fieldVarint(1, 9) + tag(3, 4)
        val bytes = fieldVarint(1, 7) + tag(8, 1) + ByteArray(8) + group + tag(9, 5) + ByteArray(4) + fieldString(2, "ok")
        val parsed = ProtoWireReader.parseFields(bytes)
        assertEquals(7L, parsed.getVarint(1))
        assertEquals("ok", parsed.getString(2))
    }

    @Test fun malformedInputReturnsWithoutLoopOrCrash() {
        val parsed = ProtoWireReader.parseFields(fieldVarint(1, 1) + byteArrayOf(0x12, 0x7f))
        assertEquals(1L, parsed.getVarint(1))
        assertTrue(parsed.size == 1)
        assertTrue(ProtoWireReader.parseFields(ByteArray(20) { 0x80.toByte() }).isEmpty())
    }
}

internal fun varint(value: Long): ByteArray {
    var remaining = value
    val out = ArrayList<Byte>()
    do { var b = (remaining and 0x7f).toInt(); remaining = remaining ushr 7; if (remaining != 0L) b = b or 0x80; out += b.toByte() } while (remaining != 0L)
    return out.toByteArray()
}
internal fun tag(number: Int, type: Int) = varint(((number shl 3) or type).toLong())
internal fun fieldVarint(number: Int, value: Long) = tag(number, 0) + varint(value)
internal fun fieldBytes(number: Int, value: ByteArray) = tag(number, 2) + varint(value.size.toLong()) + value
internal fun fieldString(number: Int, value: String) = fieldBytes(number, value.toByteArray())
