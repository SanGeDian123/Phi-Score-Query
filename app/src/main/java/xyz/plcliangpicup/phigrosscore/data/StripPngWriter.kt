package xyz.plcliangpicup.phigrosscore.data

import android.graphics.Bitmap
import java.io.DataOutputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Lossless RGB PNG, one zlib stream, with bounded strip memory instead of a full poster bitmap. */
internal class StripPngWriter(output: OutputStream, private val width: Int, private val height: Int) {
    private val out = DataOutputStream(output)
    private val deflater = Deflater(1)
    private val chunks = object : OutputStream() {
        private val buffer = ByteArray(65536)
        private var used = 0
        override fun write(value: Int) { buffer[used++] = value.toByte(); if (used == buffer.size) flush() }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            var position = offset; var remaining = length
            while (remaining > 0) {
                val count = minOf(remaining, buffer.size - used)
                bytes.copyInto(buffer, used, position, position + count)
                used += count; position += count; remaining -= count
                if (used == buffer.size) flush()
            }
        }
        override fun flush() { if (used > 0) { chunk("IDAT", buffer, used); used = 0 } }
    }
    private val compressed = DeflaterOutputStream(chunks, deflater, 32768)
    private val row = ByteArray(width * 3 + 1)
    private val pixels = IntArray(width)
    private val previousRow = IntArray(width)
    private var written = 0

    init {
        require(width > 0 && height > 0)
        out.write(byteArrayOf(137.toByte(),80,78,71,13,10,26,10))
        val header = java.io.ByteArrayOutputStream(13)
        DataOutputStream(header).apply { writeInt(width); writeInt(height); writeByte(8); writeByte(2); writeByte(0); writeByte(0); writeByte(0) }
        chunk("IHDR", header.toByteArray())
    }
    private fun chunk(type: String, bytes: ByteArray, count: Int = bytes.size) {
        val name = type.toByteArray(Charsets.US_ASCII)
        out.writeInt(count); out.write(name); out.write(bytes,0,count)
        val crc = CRC32().apply { update(name); update(bytes,0,count) }
        out.writeInt(crc.value.toInt())
    }
    suspend fun write(bitmap: Bitmap, rows: Int) {
        require(bitmap.width == width && rows in 1..bitmap.height && written + rows <= height)
        // One row is enough; the bitmap itself already owns the strip's pixels.
        for (y in 0 until rows) {
            if (y % 32 == 0) currentCoroutineContext().ensureActive()
            bitmap.getPixels(pixels,0,width,0,y,width,1)
            row[0] = 2 // Up filter compresses the tall smooth background and repeated glyph rows efficiently.
            var offset=1
            for (x in pixels.indices) {
                val pixel=pixels[x];val previous=previousRow[x]
                val r=(pixel ushr 16) and 255; val g=(pixel ushr 8) and 255; val b=pixel and 255
                row[offset++]=(r-((previous ushr 16) and 255)).toByte(); row[offset++]=(g-((previous ushr 8) and 255)).toByte(); row[offset++]=(b-(previous and 255)).toByte()
                previousRow[x]=pixel
            }
            compressed.write(row)
        }
        written += rows
    }
    fun finish() {
        check(written == height) { "图片写入不完整" }
        try { compressed.finish(); chunks.flush(); chunk("IEND",byteArrayOf()); out.flush() }
        finally { deflater.end() }
    }
    fun abort() { deflater.end() }
}
