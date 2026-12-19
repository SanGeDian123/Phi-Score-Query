package xyz.plcliangpicup.phigrosscore.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Read the signed APK as an opaque ZIP. Copy matching runs from the installed APK,
 * fetch gaps (including signature and directory) verbatim, never unpack or re-sign.
 * ZIP metadata is only a hint. The whole-file manifest digest is authoritative.
 */
internal class ApkRangeUpdate(private val client: OkHttpClient, private val request: Request, private val size: Long) {
    private data class Key(val crc: Int, val packed: Int, val unpacked: Int, val method: Int)
    private data class Entry(val key: Key, val header: String, val offset: Long)
    private data class Run(val start: Long, val end: Long, val source: Long) {
        val length get() = end - start
    }

    // PSQ release APKs are single-disk ZIP32 archives with no ZIP comment or data descriptors.
    private fun directory(file: RandomAccessFile): List<Entry> {
        val length = file.length()
        require(length in 22L..200L * 1024 * 1024)
        val end = ByteArray(22)
        file.seek(length - end.size)
        file.readFully(end)
        val e = ByteBuffer.wrap(end).order(ByteOrder.LITTLE_ENDIAN)
        require(e.getInt(0) == 0x06054b50 && e.getInt(4) == 0 && e.getShort(20).toInt() == 0)
        val count = e.getShort(10).toInt()
        val bytes = e.getInt(12)
        val start = e.getInt(16).toLong()
        require(count in 2..12000 && bytes in 1..TAIL && start >= 0 && start + bytes == length - 22)
        val data = ByteArray(bytes)
        file.seek(start)
        file.readFully(data)
        val zip = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        fun u16(i: Int) = zip.getShort(i).toInt() and 65535
        var p = 0
        val entries = List(count) {
            require(p + 46 <= bytes && zip.getInt(p) == 0x02014b50 && u16(p + 8) and 9 == 0)
            val key = Key(zip.getInt(p + 16), zip.getInt(p + 20), zip.getInt(p + 24), u16(p + 10))
            val offset = zip.getInt(p + 42).toLong()
            val nameLen = u16(p + 28)
            val next = p + 46 + nameLen + u16(p + 30) + u16(p + 32)
            require(next <= bytes && offset >= 0 && key.packed >= 0 && offset + 30 + nameLen + key.packed <= start)
            val header = String(data, p + 6, 22, Charsets.ISO_8859_1) + String(data, p + 46, nameLen, Charsets.ISO_8859_1)
            p = next
            Entry(key, header, offset)
        }
        require(p == bytes)
        return entries.sortedBy { it.offset }
    }

    private fun plan(old: List<Entry>, next: List<Entry>, limit: Long): List<Run> {
        // Exclude the last entry: the APK signing block lies between its payload and the directory.
        val previous = old.zipWithNext().associateBy { it.first.key }
        val runs = mutableListOf<Run>()
        for ((item, after) in next.zipWithNext()) {
            val (source, following) = previous[item.key] ?: continue
            val bytes = item.key.packed.toLong()
            val length = after.offset - item.offset
            if (bytes == 0L || length < bytes + 30 || following.offset - source.offset < bytes + 30) continue
            val whole = item.header == source.header && length == following.offset - source.offset
            val start = if (whole) item.offset else after.offset - bytes
            val from = if (whole) source.offset else following.offset - bytes
            val end = minOf(after.offset, limit)
            if (end <= start) continue
            val last = runs.lastOrNull()
            if (last != null && last.end == start && last.source + last.length == from) {
                runs[runs.lastIndex] = last.copy(end = end)
            } else runs.add(Run(start, end, from))
        }
        // Small fragmented resources cost more round trips than they save.
        return runs.filter { it.length >= 65536 }.sortedByDescending { it.length }.take(12).sortedBy { it.start }
    }

    private suspend fun fetch(out: RandomAccessFile, start: Long, end: Long, progress: (Long) -> Unit) {
        if (start == end) return
        val range = request.newBuilder().header("Range", "bytes=$start-${end - 1}").build()
        client.newCall(range).execute().use { response ->
            if (!response.request.url.isHttps || response.request.url.host != request.url.host)
                throw SecurityException("安装包下载被重定向到非官方服务器")
            require(response.code == 206 && response.header("Content-Range") == "bytes $start-${end - 1}/$size")
            val body = requireNotNull(response.body)
            require(body.contentLength() == -1L || body.contentLength() == end - start)
            val input = body.byteStream()
            val buffer = ByteArray(65536)
            out.seek(start)
            var remaining = end - start
            while (remaining > 0) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                if (n <= 0) throw IOException("安装包分段下载中断")
                out.write(buffer, 0, n)
                remaining -= n
                progress(n.toLong())
            }
        }
    }

    suspend fun reconstruct(installed: File, temp: File, hash: String, progress: (Long, Long) -> Unit): Boolean {
        if (size < 1024 * 1024 || !installed.isFile) return false
        return try {
            val tailStart = size - TAIL - 22
            RandomAccessFile(installed, "r").use { base ->
                val old = directory(base)
                RandomAccessFile(temp, "rw").use { out ->
                    out.setLength(size)
                    fetch(out, tailStart, size) {}
                    val runs = plan(old, directory(out), tailStart)
                    val saved = runs.sumOf { it.length }
                    if (saved < size / 8) return false
                    var downloaded = size - tailStart
                    val total = size - saved
                    val update = { n: Long -> downloaded += n; progress(downloaded, total) }
                    update(0)
                    val buffer = ByteArray(65536)
                    var cursor = 0L
                    for (run in runs) {
                        currentCoroutineContext().ensureActive()
                        fetch(out, cursor, run.start, update)
                        out.seek(run.start)
                        base.seek(run.source)
                        var remaining = run.length
                        while (remaining > 0) {
                            currentCoroutineContext().ensureActive()
                            val n = minOf(remaining, buffer.size.toLong()).toInt()
                            base.readFully(buffer, 0, n)
                            out.write(buffer, 0, n)
                            remaining -= n
                        }
                        cursor = run.end
                    }
                    fetch(out, cursor, tailStart, update)
                    val digest = MessageDigest.getInstance("SHA-256")
                    out.seek(0)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = out.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                    }
                    digest.digest().joinToString("") { "%02x".format(it) } == hash
                }
            }
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    private companion object { const val TAIL = 128 * 1024 }
}
