package xyz.plcliangpicup.phigrosscore.data

import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import coil.intercept.Interceptor
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import coil.request.ErrorResult
import coil.request.ImageResult
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.SocketTimeoutException

/** The packaged previews are independent of the editable network and original caches. */
internal object BundledCovers {
    @Volatile private var files: Map<String, String>? = null

    internal fun index(context: android.content.Context): Map<String, String> =
        files ?: synchronized(this) {
            files ?: runCatching {
                context.assets.open("covers/index.tsv").bufferedReader().useLines { rows ->
                    rows.associate { it.substringBefore('\t') to it.substringAfter('\t') }
                }
            }.getOrDefault(emptyMap()).also { files = it }
        }

    fun uri(context: android.content.Context, id: String): String? =
        index(context)[id]?.let { "file:///android_asset/covers/$it" }
}

internal object BundledAvatars {
    @Volatile private var files: Set<String>? = null

    fun uri(context: android.content.Context, key: String): String? {
        val names = files ?: synchronized(this) {
            files ?: runCatching { context.assets.list("avatars").orEmpty().toSet() }
                .getOrDefault(emptySet()).also { files = it }
        }
        val name = key.removePrefix("avatar-") + ".png"
        return if (name in names) "file:///android_asset/avatars/$name" else null
    }
}

internal fun artworkCacheId(id: String): String = when (id) {
    "Doppelganger.LeaF", "EradicationCatastrophe.NceS", "NYA.FLuoRiTe姜米條" -> "420-$id"
    else -> id
}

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

/** Let Coil recheck its memory and disk caches after an overlapping load finishes.
 * Never share an ImageResult between targets with different sizes or lifecycle owners. */
internal class SharedAssetRequests : Interceptor {
    private class Pending(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val pending = mutableMapOf<String, Pending>()

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val key = request.diskCacheKey
        if (key == null ||
            !(key.startsWith("illustration-low-v2-") || key.startsWith("avatar-"))
        ) return chain.proceed(request)

        val entry = synchronized(pending) { pending.getOrPut(key) { Pending() }.also { it.users++ } }
        try {
            return entry.mutex.withLock { chain.proceed(request) }
        } finally {
            synchronized(pending) {
                if (--entry.users == 0) pending.remove(key)
            }
        }
    }
}

/** Preview failures must reach the existing fallback promptly; original downloads keep their budget. */
@OptIn(coil.annotation.ExperimentalCoilApi::class)
internal class ArtworkPreviewDeadline(
    private val timeoutMillis: Long = 6_000,
    private val memory: (() -> MemoryCache)? = null,
    private val cache: (() -> DiskCache)? = null,
) : Interceptor {
    // Keep the snapshot pinned until decoding completes. Never promote a thumbnail to an original.
    private suspend fun localArtwork(chain: Interceptor.Chain, key: String): ImageResult? {
        val request = chain.request
        val id = key.removePrefix("illustration-low-v2-")
        val disk = cache?.invoke() ?: return null
        suspend fun decode(file: java.io.File) = chain.proceed(request.newBuilder()
            .data(file).networkCachePolicy(CachePolicy.DISABLED).build()) as? SuccessResult
        for (candidate in listOf(key, "illustration-preview-v2-${artworkCacheId(id)}", "illustration-full-${artworkCacheId(id)}")) {
            disk.openSnapshot(candidate)?.use { snapshot ->
                decode(snapshot.data.toFile())?.let { return it }
            }
        }
        val original = analysisOriginal(request.context, id).takeIf { it.isFile }
        return original?.let { decode(it) }
    }

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val key = request.diskCacheKey
        val low = key?.startsWith("illustration-low-v2-") == true
        val uri = when {
            low -> BundledCovers.uri(request.context, requireNotNull(key).removePrefix("illustration-low-v2-"))
            key?.startsWith("avatar-") == true -> BundledAvatars.uri(request.context, key)
            else -> null
        }
        if (uri != null) {
            val local = chain.proceed(request.newBuilder().data(uri)
                .diskCachePolicy(CachePolicy.DISABLED).networkCachePolicy(CachePolicy.DISABLED).build())
            if (local is SuccessResult) return local
        }
        if (low && request.diskCachePolicy.readEnabled && cache != null) {
            val memoryKey = request.memoryCacheKey
            if (memoryKey != null && request.memoryCachePolicy.readEnabled && memory?.invoke()?.get(memoryKey) != null) {
                // Coil still validates target size and bitmap compatibility. Do not fetch on a race with eviction.
                val hit = chain.proceed(request.newBuilder()
                    .networkCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED).build())
                if (hit is SuccessResult) return hit
            }
            withContext(Dispatchers.IO) { localArtwork(chain, requireNotNull(key)) }?.let { return it }
        }
        val data = request.data.toString()
        val preview = data.contains("/_ill/") && data.contains("preview=1") ||
            data.startsWith("https://raw.githubusercontent.com/Catrong/phi-plugin-ill/") && data.contains("/illLow/")
        if (!preview || !request.networkCachePolicy.readEnabled) return chain.proceed(request)
        suspend fun load(model: ImageRequest, limit: Long): ImageResult =
            withTimeoutOrNull(limit) {
                // A corrupt entry must not shadow the next source using the same disk key.
                val fresh = if (low && cache != null && model.diskCachePolicy.writeEnabled)
                    model.newBuilder().diskCachePolicy(CachePolicy.WRITE_ONLY).build() else model
                chain.proceed(fresh)
            }
                ?: ErrorResult(null, model, SocketTimeoutException("曲绘预览加载超时"))

        // All sources write the same entry under the per-song lock.
        val base = xyz.plcliangpicup.phigrosscore.BuildConfig.API_BASE_URL.trimEnd('/') + "/_ill/illLow/"
        val name = data.removePrefix(base).substringBefore('?')
        if (!data.startsWith(base) || !name.endsWith(".png") || '/' in name ||
            request.diskCacheKey?.startsWith("illustration-low-v2-") != true) return load(request, timeoutMillis)
        val first = load(request, minOf(timeoutMillis, 3000L))
        if (first !is ErrorResult) return first
        val raw = request.newBuilder().data(base + name).build()
        val direct = load(raw, minOf(timeoutMillis, 2500L))
        if (direct !is ErrorResult) return direct
        val backup = request.newBuilder()
            .data("https://raw.githubusercontent.com/Catrong/phi-plugin-ill/main/illLow/$name")
            .build()
        return load(backup, minOf(timeoutMillis, 3500L))
    }
}
