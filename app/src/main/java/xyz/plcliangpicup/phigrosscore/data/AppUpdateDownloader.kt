package xyz.plcliangpicup.phigrosscore.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal class AppUpdateDownloader(baseUrl: String, httpClient: OkHttpClient) {
    private val officialHost = baseUrl.toHttpUrlOrNull()?.host
    // APKs may take longer than API calls. Keep the idle-read timeout, but allow
    // a download that is still receiving data to finish on a slow connection.
    private val client = httpClient.newBuilder().callTimeout(0, TimeUnit.MILLISECONDS).build()

    suspend fun download(
        update: AppUpdateManifest,
        destination: File,
        installed: File? = null,
        onProgress: (Long, Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val downloadUrl = update.apkUrl.toHttpUrlOrNull() ?: throw IOException("安装包下载地址无效")
        if (!downloadUrl.isHttps || downloadUrl.host != officialHost) {
            throw SecurityException("安装包必须来自官方 HTTPS 更新服务器")
        }
        val expectedHash = update.sha256.trim().lowercase()
        if (!expectedHash.matches(Regex("[0-9a-f]{64}"))) {
            throw SecurityException("服务器返回的安装包校验值无效")
        }
        val expectedSize = update.sizeBytes
        if (expectedSize != null && (expectedSize <= 0 || expectedSize > MAX_APK_BYTES)) {
            throw IOException("更新清单中的安装包大小无效，请重新检查更新")
        }
        val parent = destination.absoluteFile.parentFile!!
        if (!parent.isDirectory && !parent.mkdirs()) {
            throw IOException("无法创建安装包目录，请检查存储空间后重试")
        }
        val temp = File(parent, "${destination.name}.download")
        val request = Request.Builder().url(downloadUrl)
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-cache")
            .get().build()
        try {
            val reused = installed != null && expectedSize != null &&
                ApkRangeUpdate(client, request, expectedSize).reconstruct(installed, temp, expectedHash, onProgress)
            if (!reused) for (attempt in 0 until ATTEMPTS) {
                currentCoroutineContext().ensureActive()
                try {
                    receive(update, request, temp, expectedHash, onProgress)
                    break
                } catch (error: DownloadNetworkException) {
                    if (attempt == ATTEMPTS - 1) {
                        throw IOException("安装包下载失败，已自动重试 ${ATTEMPTS - 1} 次：${error.message}", error)
                    }
                    delay(if (attempt == 0) 600L else 1_800L)
                }
            }
            // Saving a completed file must never start another network download.
            try {
                if (!temp.renameTo(destination)) temp.copyTo(destination, overwrite = true)
            } catch (error: IOException) {
                throw IOException("安装包已下载，但保存失败，请检查存储空间后重试", error)
            }
            destination
        } finally {
            temp.delete()
        }
    }

    private suspend fun receive(
        update: AppUpdateManifest,
        request: Request,
        temp: File,
        expectedHash: String,
        onProgress: (Long, Long) -> Unit,
    ) {
        val response = try {
            client.newCall(request).execute()
        } catch (error: IOException) {
            throw DownloadNetworkException(error.message ?: "连接中断", error)
        }
        response.use {
            if (response.code != 200) {
                val message = "服务器返回 HTTP ${response.code}"
                if (response.code in 500..599 || response.code == 408 || response.code == 429) {
                    throw DownloadNetworkException(message)
                }
                throw IOException("安装包下载失败：$message，请重新检查更新")
            }
            if (!response.request.url.isHttps || response.request.url.host != officialHost) {
                throw SecurityException("安装包下载被重定向到非官方服务器")
            }
            val body = response.body ?: throw IOException("服务器未返回安装包内容")
            val contentLength = body.contentLength()
            if (contentLength > MAX_APK_BYTES) throw IOException("安装包大小异常")
            if (update.sizeBytes != null && contentLength >= 0 && update.sizeBytes != contentLength) {
                throw IOException("安装包大小与更新清单不一致，请重新检查更新")
            }
            val total = update.sizeBytes ?: contentLength
            val digest = MessageDigest.getInstance("SHA-256")
            var received = 0L
            onProgress(0, total)
            body.byteStream().use { input ->
                try {
                    temp.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = try {
                                input.read(buffer)
                            } catch (error: IOException) {
                                throw DownloadNetworkException(error.message ?: "连接中断", error)
                            }
                            if (count < 0) break
                            received += count
                            if (received > MAX_APK_BYTES || (total >= 0 && received > total)) {
                                throw SecurityException("安装包大小异常，请重新检查更新")
                            }
                            output.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                            onProgress(received, total)
                            // A proxy may leave a chunked response open after all APK
                            // bytes arrive. The manifest length and hash are sufficient
                            // to verify completion without waiting for a trailing EOF.
                            if (total > 0 && received == total) break
                        }
                    }
                } catch (error: DownloadNetworkException) {
                    throw error
                } catch (error: IOException) {
                    throw IOException("安装包保存失败：${error.message}", error)
                }
            }
            if (received == 0L || (total >= 0 && received != total)) {
                throw DownloadNetworkException("连接中断，安装包下载不完整")
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            if (actualHash != expectedHash) throw SecurityException("安装包校验失败，请重新检查更新")
        }
    }

    private class DownloadNetworkException(message: String, cause: IOException? = null) : IOException(message, cause)

    private companion object {
        const val ATTEMPTS = 3
        const val MAX_APK_BYTES = 200L * 1024 * 1024
    }
}
