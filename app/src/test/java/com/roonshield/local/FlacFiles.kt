package com.roonshield.local

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/** Builds the head of a FLAC file in memory: enough for the tag reader, no audio. */
object FlacFiles {
    fun bytes(tags: Map<String, String>, pictureBytes: Int = 0, id3Bytes: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        if (id3Bytes > 0) {
            out.write("ID3".toByteArray()); out.write(byteArrayOf(4, 0, 0))
            out.write(byteArrayOf((id3Bytes shr 21 and 0x7f).toByte(), (id3Bytes shr 14 and 0x7f).toByte(), (id3Bytes shr 7 and 0x7f).toByte(), (id3Bytes and 0x7f).toByte()))
            out.write(ByteArray(id3Bytes))
        }
        out.write("fLaC".toByteArray())
        block(out, type = 0, body = ByteArray(34), last = false) // STREAMINFO
        if (pictureBytes > 0) block(out, type = 6, body = ByteArray(pictureBytes), last = false)
        val comments = ByteArrayOutputStream()
        fun le(v: Int) = comments.write(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte()))
        val vendor = "test".toByteArray()
        le(vendor.size); comments.write(vendor); le(tags.size)
        tags.forEach { (k, v) -> val e = "$k=$v".toByteArray(Charsets.UTF_8); le(e.size); comments.write(e) }
        block(out, type = 4, body = comments.toByteArray(), last = true)
        out.write(ByteArray(64)) // stand-in for audio frames
        return out.toByteArray()
    }

    private fun block(out: ByteArrayOutputStream, type: Int, body: ByteArray, last: Boolean) {
        out.write(type or (if (last) 0x80 else 0))
        out.write(byteArrayOf((body.size shr 16).toByte(), (body.size shr 8).toByte(), body.size.toByte()))
        out.write(body)
    }

    fun write(file: File, album: String?, artist: String?, albumArtist: String? = null) {
        file.parentFile?.mkdirs()
        file.writeBytes(bytes(listOfNotNull(album?.let { "ALBUM" to it }, artist?.let { "ARTIST" to it }, albumArtist?.let { "ALBUMARTIST" to it }).toMap()))
    }
}

/** A plain folder on disk as a [StorageNode], for exercising the scanner without a network share. */
class FileNode(private val file: File, private val opened: MutableList<String>? = null) : StorageNode {
    override val name: String get() = file.name
    override val isDirectory: Boolean get() = file.isDirectory
    override val lastModified: Long get() = file.lastModified()
    override fun children(): List<StorageNode> = file.listFiles().orEmpty().map { FileNode(it, opened) }
    override fun open(): InputStream { opened?.add(file.name); return file.inputStream() }
}
