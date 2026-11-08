package xyz.plcliangpicup.phigrosscore.data

import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import coil.intercept.Interceptor
import coil.request.ErrorResult
import coil.request.ImageResult
import kotlinx.coroutines.withTimeoutOrNull
import java.net.SocketTimeoutException

/** Reuse TLS connections without letting image prefetch occupy the API request queue. */
internal object ResourceHttp {
    private val connections = ConnectionPool(8, 5, TimeUnit.MINUTES)
    fun builder(): OkHttpClient.Builder = OkHttpClient.Builder()
        .connectionPool(connections)
        .dispatcher(Dispatcher().apply { maxRequests = 32; maxRequestsPerHost = 8 })
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
}

/** Preview failures must reach the existing fallback promptly; original downloads keep their budget. */
internal class ArtworkPreviewDeadline(private val timeoutMillis: Long = 6_000) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val data=chain.request.data.toString()
        val preview=data.contains("/_ill/") && data.contains("preview=1") ||
            data.startsWith("https://raw.githubusercontent.com/Catrong/phi-plugin-ill/") && data.contains("/illLow/")
        if(!preview)return chain.proceed(chain.request)
        return withTimeoutOrNull(timeoutMillis){chain.proceed(chain.request)} ?:
            ErrorResult(null,chain.request,SocketTimeoutException("曲绘预览加载超时"))
    }
}
