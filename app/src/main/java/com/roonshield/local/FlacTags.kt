package com.roonshield.local

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream

/**
 * Reads the tags (Vorbis comments) from the head of a FLAC file. Only the metadata blocks are
 * touched, and large ones such as embedded cover art are skipped, so this costs a few kilobytes
 * even over a network share.
 */
object FlacTags {
    private const val BLOCK_VORBIS_COMMENT = 4
    private const val MAX_COMMENT_BLOCK = 4 * 1024 * 1024
    private const val MAX_BLOCKS = 64

    /** Tag map with upper-case keys (first value wins), or null if this is not a readable FLAC. */
    fun read(stream: InputStream): Map<String, String>? = try {
        val input = DataInputStream(stream)
        val magic = ByteArray(4).also { input.readFully(it) }
        if (magic.isId3()) {
            // An ID3v2 tag glued on the front: 10 byte header, size is 4 x 7 bits.
            val rest = ByteArray(6).also { input.readFully(it) }
            val size = (rest[2].toInt() and 0x7f shl 21) or (rest[3].toInt() and 0x7f shl 14) or
                (rest[4].toInt() and 0x7f shl 7) or (rest[5].toInt() and 0x7f)
            input.skipFully(size.toLong())
            input.readFully(magic)
        }
        if (!magic.contentEquals(FLAC_MAGIC)) null else readBlocks(input)
    } catch (e: EOFException) {
        null
    }

    private fun readBlocks(input: DataInputStream): Map<String, String>? {
        repeat(MAX_BLOCKS) {
            val header = input.readUnsignedByte()
            val last = header and 0x80 != 0
            val type = header and 0x7f
            val length = (input.readUnsignedByte() shl 16) or (input.readUnsignedByte() shl 8) or input.readUnsignedByte()
            if (type == BLOCK_VORBIS_COMMENT) {
                if (length > MAX_COMMENT_BLOCK) return null
                return parseComments(ByteArray(length).also { input.readFully(it) })
            }
            input.skipFully(length.toLong())
            if (last) return emptyMap()
        }
        return emptyMap()
    }

    private fun parseComments(block: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var pos = 0
        fun int(): Int {
            if (pos + 4 > block.size) throw EOFException()
            val v = (block[pos].toInt() and 0xff) or (block[pos + 1].toInt() and 0xff shl 8) or
                (block[pos + 2].toInt() and 0xff shl 16) or (block[pos + 3].toInt() and 0xff shl 24)
            pos += 4
            return v
        }
        fun text(len: Int): String {
            if (len < 0 || pos + len > block.size) throw EOFException()
            return String(block, pos, len, Charsets.UTF_8).also { pos += len }
        }
        text(int()) // vendor string
        val count = int()
        repeat(count) {
            val entry = text(int())
            val eq = entry.indexOf('=')
            if (eq > 0) {
                val value = entry.substring(eq + 1).trim()
                if (value.isNotEmpty()) out.putIfAbsent(entry.substring(0, eq).trim().uppercase(), value)
            }
        }
        return out
    }

    private fun DataInputStream.skipFully(count: Long) {
        var left = count
        while (left > 0) {
            val skipped = skip(left)
            if (skipped > 0) { left -= skipped; continue }
            if (read() < 0) throw EOFException()
            left--
        }
    }

    private fun ByteArray.isId3() = this[0] == 'I'.code.toByte() && this[1] == 'D'.code.toByte() && this[2] == '3'.code.toByte()
    private val FLAC_MAGIC = byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte())
}
