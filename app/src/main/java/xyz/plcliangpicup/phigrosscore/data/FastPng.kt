package xyz.plcliangpicup.phigrosscore.data

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Opaque Canvas reports keep their exact RGB pixels with the shared fast lossless encoder. */
internal suspend fun writeReportPng(bitmap: Bitmap, target: File) = withContext(Dispatchers.IO) {
    target.parentFile?.mkdirs()
    val temporary=File.createTempFile("report-", ".png.tmp", target.parentFile)
    try {
        temporary.outputStream().buffered(65536).use { output ->
            val png=StripPngWriter(output,bitmap.width,bitmap.height)
            try {png.write(bitmap,bitmap.height);png.finish()}catch(error:Throwable){png.abort();throw error}
        }
        Files.move(temporary.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING)
    } finally {temporary.delete()}
}
