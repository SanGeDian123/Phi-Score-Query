package xyz.plcliangpicup.phigrosscore.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class CacheStore(private val context: Context, private val json: Json) {
    private val snapshotFile = File(context.filesDir, "cache/b30.json")
    private val songCatalogFile = File(context.filesDir, "cache/song-catalog.json")
    val imageFile = File(context.filesDir, "b30/latest.png")
    private val legacyRewindImageFile = File(context.filesDir, "time-rewind/b30.png")
    @Volatile var rewindRevision: String? = null
    private fun rewindImageFor(revision: String?) = File(context.filesDir, "time-rewind/b19-$TIME_REWIND_P1_RULES${revision?.let { "-${it.take(16)}" }.orEmpty()}.png")
    val rewindImageFile: File get() = rewindImageFor(rewindRevision)
    val rewindP30ImageFile = File(context.filesDir, "time-rewind/p30.png")
    val bestNImageFile = File(context.filesDir, "b30/best-n.png")
    private val legacyP30ImageFile = File(context.filesDir, "p30/latest.png")
    val p30ImageFile = File(context.filesDir, "p30/top30-v2.png")
    private val legacyCustomRankingImageFile = File(context.filesDir, "custom-ranking/latest.png")
    val customB30ImageFile = File(context.filesDir, "custom-ranking/b30.png")
    val customP30ImageFile = File(context.filesDir, "custom-ranking/p30.png")

    suspend fun saveSnapshot(snapshot: B30Snapshot) = withContext(Dispatchers.IO) {
        snapshotFile.parentFile?.mkdirs()
        val temp = File(snapshotFile.parentFile, "${snapshotFile.name}.tmp")
        temp.writeText(json.encodeToString(B30Snapshot.serializer(), snapshot))
        if (!temp.renameTo(snapshotFile)) {
            snapshotFile.writeText(temp.readText())
            temp.delete()
        }
    }

    suspend fun readSnapshot(): B30Snapshot? = withContext(Dispatchers.IO) {
        runCatching {
            if (!snapshotFile.exists()) null
            else json.decodeFromString(B30Snapshot.serializer(), snapshotFile.readText())
        }.getOrNull()
    }

    suspend fun saveSongCatalog(catalog: RemoteSongCatalog) = withContext(Dispatchers.IO) {
        songCatalogFile.parentFile?.mkdirs()
        val temp = File(songCatalogFile.parentFile, "${songCatalogFile.name}.tmp")
        temp.writeText(json.encodeToString(RemoteSongCatalog.serializer(), catalog))
        if (!temp.renameTo(songCatalogFile)) {
            songCatalogFile.writeText(temp.readText())
            temp.delete()
        }
    }

    suspend fun readSongCatalog(): RemoteSongCatalog? = withContext(Dispatchers.IO) {
        runCatching {
            if (!songCatalogFile.exists()) null
            else json.decodeFromString(RemoteSongCatalog.serializer(), songCatalogFile.readText())
        }.getOrNull()
    }

    suspend fun saveImage(bytes: ByteArray, kind: RankingImageKind, timeRewind: Boolean = false, legacyRevision: String? = rewindRevision): File = withContext(Dispatchers.IO) {
        val destination = if (timeRewind) { if (kind == RankingImageKind.B30) rewindImageFor(legacyRevision) else rewindP30ImageFile }
        else if (kind == RankingImageKind.B30) imageFile else p30ImageFile
        // Keep the PNG contract for gallery export and sharing, including offline use.
        destination.parentFile?.mkdirs()
        val temp = File.createTempFile("ranking-", ".tmp", destination.parentFile)
        try {
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: throw IOException("成绩图解码失败")
            try {
                temp.outputStream().buffered().use { stream ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                        throw IOException("成绩图保存失败")
                    }
                }
            } finally {
                bitmap.recycle()
            }
            Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            destination
        } finally {
            temp.delete()
        }
    }

    suspend fun saveBestNImage(bytes: ByteArray): File = withContext(Dispatchers.IO) {
        saveBytes(bytes, bestNImageFile)
    }

    suspend fun saveCustomRankingImage(bytes: ByteArray, ranking: String): File = withContext(Dispatchers.IO) {
        val destination = if (ranking.equals("p30", ignoreCase = true)) {
            customP30ImageFile
        } else {
            customB30ImageFile
        }
        saveBytes(bytes, destination)
    }

    private fun saveBytes(bytes: ByteArray, destination: File): File {
        destination.parentFile?.mkdirs()
        val temp = File(destination.parentFile, "${destination.name}.tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(destination)) {
            destination.writeBytes(bytes)
            temp.delete()
        }
        return destination
    }

    suspend fun deleteImage() = withContext(Dispatchers.IO) {
        listOf(imageFile, bestNImageFile, p30ImageFile, legacyP30ImageFile, rewindImageFile, legacyRewindImageFile, rewindP30ImageFile).forEach { destination ->
            val temp = File(destination.parentFile, "${destination.name}.tmp")
            if (temp.exists() && !temp.delete()) {
                throw IllegalStateException("无法删除旧的成绩图临时文件")
            }
            if (destination.exists() && !destination.delete()) {
                throw IllegalStateException("无法删除旧的成绩图")
            }
        }
    }

    suspend fun deleteCustomRankingImages() = withContext(Dispatchers.IO) {
        listOf(legacyCustomRankingImageFile, customB30ImageFile, customP30ImageFile).forEach { destination ->
            if (destination.exists() && !destination.delete()) {
                throw IllegalStateException("无法删除自定义 BP30 图片")
            }
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        rewindImageFile.delete()
        rewindP30ImageFile.delete()
        snapshotFile.delete()
        songCatalogFile.delete()
        imageFile.delete()
        bestNImageFile.delete()
        p30ImageFile.delete()
        legacyP30ImageFile.delete()
        legacyCustomRankingImageFile.delete()
        customB30ImageFile.delete()
        customP30ImageFile.delete()
    }
}
