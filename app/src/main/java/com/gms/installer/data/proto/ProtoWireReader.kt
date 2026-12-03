package com.gms.installer.data.proto

class ProtoWireReader private constructor(private val data: ByteArray) {
    data class WireField(
        val number: Int,
        val wireType: Int,
        val varint: Long? = null,
        val bytes: ByteArray? = null,
    )

    companion object {
        fun parseFields(bytes: ByteArray): List<WireField> = ProtoWireReader(bytes).parse()
    }

    private var position = 0

    private fun parse(endGroup: Int? = null): List<WireField> {
        val result = mutableListOf<WireField>()
        while (position < data.size) {
            val start = position
            try {
                val tag = readVarint()
                if (tag == 0L) break
                val number = (tag ushr 3).toInt()
                val type = (tag and 7).toInt()
                if (number <= 0) break
                when (type) {
                    0 -> result += WireField(number, type, varint = readVarint())
                    1 -> { ensureAvailable(8); result += WireField(number, type, bytes = readBytes(8)) }
                    2 -> {
                        val length = readVarint()
                        if (length < 0 || length > Int.MAX_VALUE || length > data.size - position) throw MalformedProtoException("长度字段越界")
                        result += WireField(number, type, bytes = readBytes(length.toInt()))
                    }
                    3 -> { skipGroup(number); result += WireField(number, type) }
                    4 -> {
                        if (endGroup == number) return result
                        throw MalformedProtoException("意外的 end-group")
                    }
                    5 -> { ensureAvailable(4); result += WireField(number, type, bytes = readBytes(4)) }
                    else -> throw MalformedProtoException("未知 wire type: $type")
                }
            } catch (_: MalformedProtoException) {
                position = data.size
            }
            if (position <= start) break
        }
        return result
    }

    private fun skipGroup(groupNumber: Int) {
        while (position < data.size) {
            val tag = readVarint()
            val number = (tag ushr 3).toInt()
            when ((tag and 7).toInt()) {
                0 -> readVarint()
                1 -> { ensureAvailable(8); position += 8 }
                2 -> {
                    val length = readVarint()
                    if (length < 0 || length > data.size - position) throw MalformedProtoException("组内长度越界")
                    position += length.toInt()
                }
                3 -> skipGroup(number)
                4 -> if (number == groupNumber) return else throw MalformedProtoException("组不匹配")
                5 -> { ensureAvailable(4); position += 4 }
                else -> throw MalformedProtoException("组内 wire type 非法")
            }
        }
        throw MalformedProtoException("组未结束")
    }

    private fun readVarint(): Long {
        var value = 0L
        for (shift in 0 until 64 step 7) {
            ensureAvailable(1)
            val byte = data[position++].toInt() and 0xff
            value = value or ((byte and 0x7f).toLong() shl shift)
            if (byte and 0x80 == 0) return value
        }
        throw MalformedProtoException("varint 过长")
    }

    private fun readBytes(length: Int): ByteArray {
        ensureAvailable(length)
        return data.copyOfRange(position, position + length).also { position += length }
    }

    private fun ensureAvailable(length: Int) {
        if (length < 0 || position > data.size - length) throw MalformedProtoException("Protobuf 数据不完整")
    }

    private class MalformedProtoException(message: String) : Exception(message)
}

fun List<ProtoWireReader.WireField>.getBytesList(fieldNumber: Int): List<ByteArray> =
    filter { it.number == fieldNumber && it.wireType == 2 }.mapNotNull { it.bytes }

fun List<ProtoWireReader.WireField>.getString(fieldNumber: Int): String? =
    getBytesList(fieldNumber).firstOrNull()?.toString(Charsets.UTF_8)

fun List<ProtoWireReader.WireField>.getVarint(fieldNumber: Int): Long? =
    firstOrNull { it.number == fieldNumber && it.wireType == 0 }?.varint
